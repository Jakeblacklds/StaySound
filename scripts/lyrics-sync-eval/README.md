# Lyric sync eval

Scores the Tauri word-timing pipeline against Apple's human word timings
(lyricsplus "Word" TTML) on songs whose local file is the same master.
Data (references, stems, runs) lives in `~/Library/Caches/staysound-lyrics-eval`.

    python3 prepare.py                                   # refs, LRCLIB cues, Demucs stems
    SKIP_REFINE=1 python3 harness.py whisper retime mfa exp eval --tag head
    python3 summarize.py head                            # word-onset error
    python3 ends.py head                                 # line-final word-end error

`songs.json` marks references with a constant offset (`referenceOffset`); they are
left out of raw scores. Apple *Line* references are not onset-accurate; don't use them.
The harness reads scripts live from the repo: set `PIPELINE_REPO` to a snapshot
before editing mid-run.
