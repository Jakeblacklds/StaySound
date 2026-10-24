"""Offline replica of the Tauri lyric pipeline, scored against Apple timings.

  python3 harness.py <stage...> [--tag NAME] [--songs a,b]
  stages: whisper retime mfa exp eval

Every script is read from the checkout (or PIPELINE_REPO), so edits are
tested as shipped; snapshot the repo before editing mid-run. The Rust glue of
save_local_generated_lyrics is replicated here: MFA "align" pass, Qwen/SOFA
vote with the pre-MFA draft, MFA "phones-only" for Spanish, then pYIN.
Set SKIP_REFINE=1 to skip pYIN (it only moves word ends).
"""
import json
import os
import re
import shutil
import subprocess
import sys
import time

from common import (APP_CACHE, APP_SUPPORT, DATA, DEMUCS_PY, EXP_PY, EXP_ROOT, HERE, MFA_PY, REPO, SONGS,
                    onset_errors, stats, vocals)


def rust_scripts():
    source = (REPO / "src-tauri/src/karaoke.rs").read_text()
    whisper, mfa = re.findall(r'let script = r#"(.*?)"#;', source, flags=re.S)
    return whisper, mfa


def python_file(name):
    return (REPO / "src-tauri/python" / name).read_text()


def run_dir(song_id, tag):
    path = DATA / "runs" / tag / song_id
    path.mkdir(parents=True, exist_ok=True)
    return path


def run(cmd, env=None, **kwargs):
    started = time.time()
    result = subprocess.run(cmd, env={**os.environ, **(env or {})}, capture_output=True, text=True, **kwargs)
    if result.returncode:
        raise RuntimeError(f"{pathlib_name(cmd[0])} failed: {result.stderr[-2500:]}")
    return result, time.time() - started


def pathlib_name(value):
    return str(value).rsplit("/", 1)[-1]


def node_bundle():
    """Bundle the TypeScript retime/language helpers once per run."""
    out = HERE / ".build" / "retime.mjs"
    out.parent.mkdir(exist_ok=True)
    run([str(REPO / "node_modules/.bin/esbuild"), str(HERE / "retime.ts"), "--bundle", "--platform=node",
         "--format=esm", "--packages=external", f"--outfile={out}", "--log-level=warning"])
    return out


def provider_phrases(song_id):
    """LRCLIB line cues, the canonical text a song without Apple lyrics gets."""
    data = json.loads((DATA / "lrc" / f"{song_id}.json").read_text())
    rows = []
    for raw in data["syncedLyrics"].splitlines():
        match = re.match(r"\[(\d+):(\d+(?:\.\d+)?)\](.*)", raw)
        if match:
            rows.append((round((int(match[1]) * 60 + float(match[2])) * 1000), match[3].strip()))
    phrases = []
    for index, (start, text) in enumerate(rows):
        if text:
            end = rows[index + 1][0] if index + 1 < len(rows) else start + 5000
            phrases.append({"text": text, "startMs": start, "endMs": min(end, start + 12000)})
    return phrases


def stage_whisper(song_id, tag):
    out = run_dir(song_id, tag) / "draft.json"
    if out.exists():
        return
    phrases = run_dir(song_id, tag) / "phrases.json"
    phrases.write_text(json.dumps(provider_phrases(song_id)))
    # The app derives Whisper's language from the provider text.
    language = run(["node", str(BUNDLE), "language", str(phrases)])[0].stdout.strip()
    hints = phrases.read_text() if language == "en-es" else "[]"
    whisper, _ = rust_scripts()
    run([str(DEMUCS_PY), "-c", whisper, str(vocals(song_id)), str(out), language,
         "mlx-community/whisper-large-v3-turbo", hints],
        env={"PATH": f"{DEMUCS_PY.parent}:{os.environ['PATH']}", "HF_HOME": str(APP_SUPPORT / "mlx-models"),
             "HF_HUB_CACHE": str(APP_SUPPORT / "mlx-models/hub")})


def stage_retime(song_id, tag):
    out = run_dir(song_id, tag) / "retimed.json"
    if not out.exists():
        directory = run_dir(song_id, tag)
        run(["node", str(BUNDLE), "retime", str(directory / "draft.json"), str(directory / "phrases.json"), str(out)])


def mfa_align(song_id, lyrics_path, job, mode):
    lyrics = json.loads(lyrics_path.read_text())
    _, script = rust_scripts()
    job.mkdir(parents=True, exist_ok=True)
    (job / "lyrics-input.json").write_text(json.dumps(lyrics, ensure_ascii=False))
    run([str(MFA_PY), "-c", python_file("phoneme_timing.py") + "\n" + script, str(vocals(song_id)),
         str(job / "lyrics-input.json"), str(job / "lyrics-aligned.json"), str(job), lyrics["language"], mode],
        env={"PATH": f"{MFA_PY.parent}:{os.environ['PATH']}", "MFA_ROOT_DIR": str(APP_CACHE / "mfa-models")})
    return json.loads((job / "lyrics-aligned.json").read_text())


def stage_mfa(song_id, tag):
    out = run_dir(song_id, tag) / "mfa.json"
    if not out.exists():
        aligned = mfa_align(song_id, run_dir(song_id, tag) / "retimed.json", run_dir(song_id, tag) / "mfa-job", "align")
        out.write_text(json.dumps(aligned, ensure_ascii=False))


def stage_exp(song_id, tag):
    out = run_dir(song_id, tag) / "exp.json"
    if out.exists():
        return
    job = run_dir(song_id, tag) / "exp-job"
    shutil.rmtree(job, ignore_errors=True)
    job.mkdir()
    for name in ("phoneme_timing.py", "refine_sustains.py"):
        (job / name).write_text(python_file(name))
    (job / "align.py").write_text(python_file("experimental_alignment.py"))
    (job / "lyrics-input.json").write_text((run_dir(song_id, tag) / "mfa.json").read_text())
    run([str(EXP_PY), str(job / "align.py"), str(vocals(song_id)), str(job / "lyrics-input.json"),
         str(job / "lyrics-aligned.json"), str(EXP_ROOT / "assets"), "defer-refinement",
         str(run_dir(song_id, tag) / "retimed.json")], env={"HF_HUB_OFFLINE": "1", "PYTHONUNBUFFERED": "1"})
    aligned = json.loads((job / "lyrics-aligned.json").read_text())
    spanish = [i for i, line in enumerate(aligned["lines"]) if (line.get("language") or aligned["language"]) == "es"]
    if spanish:
        subset = job / "spanish-input.json"
        subset.write_text(json.dumps({**aligned, "language": "es", "lines": [aligned["lines"][i] for i in spanish]},
                                     ensure_ascii=False))
        try:
            refined = mfa_align(song_id, subset, job / "spanish-mfa", "phones-only")
            if len(refined["lines"]) == len(spanish):
                for index, line in zip(spanish, refined["lines"]):
                    aligned["lines"][index] = line
        except RuntimeError as error:
            print("  spanish phones failed", str(error)[-200:])
    (job / "final.json").write_text(json.dumps(aligned, ensure_ascii=False))
    if not os.environ.get("SKIP_REFINE"):
        run([str(EXP_PY), str(job / "refine_sustains.py"), str(vocals(song_id)), str(job / "final.json")])
    out.write_text((job / "final.json").read_text())


def stage_eval(song_id, tag):
    for name in ("draft", "retimed", "mfa", "exp"):
        path = run_dir(song_id, tag) / f"{name}.json"
        if path.exists():
            s = stats(onset_errors(song_id, json.loads(path.read_text())))
            print(f"  {name:8s} median {s['median']:4d} p90 {s['p90']:4d} <50 {s['<50']:3d}% <100 {s['<100']:3d}% bias {s['bias']}")


if __name__ == "__main__":
    args = sys.argv[1:]
    tag, songs = "head", list(SONGS)
    if "--tag" in args:
        tag = args.pop(args.index("--tag") + 1); args.remove("--tag")
    if "--songs" in args:
        songs = args.pop(args.index("--songs") + 1).split(","); args.remove("--songs")
    BUNDLE = node_bundle()
    for song_id in songs:
        print(f"== {song_id}", flush=True)
        for stage in args:
            try:
                started = time.time()
                globals()[f"stage_{stage}"](song_id, tag)
                if stage != "eval":
                    print(f"  {stage} {time.time() - started:.0f}s", flush=True)
            except Exception as error:
                print(f"  {stage} ERROR {str(error)[-600:]}", flush=True)
            sys.stdout.flush()
