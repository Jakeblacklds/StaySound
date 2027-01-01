# Lyric sync evaluation

Run from this directory. Data stays outside the checkout in
`~/Library/Caches/staysound-lyrics-eval` (override with `LYRICS_EVAL_DATA`).
Each tag reuses existing outputs. Use a fresh tag after changing model, code or input.
The harness reads the desktop scripts and archived baseline from the checkout. To freeze them for a run,
point `PIPELINE_REPO` at a snapshot with dependencies installed.

## JamendoLyrics pilot

See [the evaluation and recommendations](../../docs/lyrics-alignment-pilot.md).
The eight tracks use JamendoLyrics MultiLang revision de188c96. The evaluation
requires ffmpeg, curl, Node, the repository dependencies and StaySound's local
macOS runtimes. The optional models each take approximately 2.33 GB. Check the
track terms in `pilot/songs.csv` and the model cards before redistribution.
The preparation command downloads public benchmark data and model weights.
Audio, lyrics and weights stay in the cache. Model inference is local.

```sh
export PYTHONDONTWRITEBYTECODE=1
PY="$HOME/Library/Application Support/com.staysound.desktop/lyrics-music/runtime/bin/python"
python3 prepare_jamendo.py --models sylla music --separate
export HF_HUB_OFFLINE=1
"$PY" jamendo.py mix
"$PY" jamendo.py vocals
"$PY" jamendo.py music
"$PY" music_release.py
python3 jamendo_score.py mix vocals music release fusion hybrid
python3 jamendo_score.py mix vocals music --calibrated
```

To run the integrated Python engine on all eight recordings with the same
FFmpeg and verified assets as an existing desktop installation, use the following
commands after preparing the songs. The integrated mode verifies the assets and
downloads any missing files. It writes only to the evaluation directory and the
specified model cache. It never updates a library lyric.

```sh
APP="$HOME/Library/Application Support/com.staysound.desktop"
"$PY" jamendo.py integrated --tag integrated-v1 --assets "$APP/lyrics-music/assets" --ffmpeg "$APP/lyrics-music/runtime/bin/ffmpeg"
python3 jamendo_score.py integrated --tag integrated-v1
```

The default scoring set excludes HILA and Palabras, used for calibration.
`mix` and `vocals` use Sylla on the original audio and Demucs respectively.
`music` uses Music-CTC on the mix. `--calibrated` applies a fixed onset adjustment
to individual CTC systems. `fusion` always averages both corrected starts.
`hybrid` uses raw Music-CTC starts and Sylla ends. `release` uses Music-CTC
and the first subsequent StaySound voice-off. Only line ends before a pause
of at least 400 ms are scored. Missing predictions fail the paired comparison.

The historical desktop comparison requires a preserved pre-1.1.4 installation with Qwen, SOFA and MFA. These packages are no longer installed by the app. The archived baseline uses legacyRetime.ts and legacy_mfa.py.
The default MFA path is in the desktop cache. For an older runtime located in
Application Support, point `MFA_PY` to its Python via a symlink without spaces
because Kaldi may fail on spaces in the executable path.

```sh
# Only needed with the older MFA location
pilot="${LYRICS_EVAL_DATA:-$HOME/Library/Caches/staysound-lyrics-eval}/pilot"
test -e "$pilot/mfa" || ln -s "$HOME/Library/Application Support/com.staysound.desktop/mfa-runtime" "$pilot/mfa"
export MFA_PY="$pilot/mfa/bin/python"

unset SKIP_REFINE
python3 jamendo.py desktop
python3 jamendo_score.py retimed mfa exp music fusion
python3 jamendo_score.py exp mix vocals music fusion --calibrated
python3 -m unittest discover
```

These tests use the supplied text with line breaks only. Timing annotations
are read for scoring. The desktop replica stops if the text match is below
the UI threshold or a required stage fails. It checks containment before
choosing the MFA or draft baseline, without launching Rust or simulating user
edits or playback. Demucs uses random shifts, so keep the same stems
when comparing variants. The CTC implementation uses torchaudio 2.5.1.

## Library references

Compare the Tauri word-timing pipeline against Apple word timings (lyricsplus
"Word" TTML) on the same master. The preparation command queries external
providers using the song metadata listed in songs.json.

```sh
python3 prepare.py
python3 harness.py whisper retime mfa exp eval --tag head
python3 summarize.py head
python3 ends.py head
```

References marked `referenceOffset` are excluded from raw scores. Line-only
references cannot be used. The summary reports the number of matched words
out of all eligible reference words in the available runs. Percentiles use
nearest rank. `SKIP_REFINE=1` is only for diagnostics because the final
acoustic stage changes some onsets as well as ends.
