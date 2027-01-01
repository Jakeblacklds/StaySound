//! Own the local Python process. Only the pipe carries lyrics and file paths.
use super::{GeneratedLyrics, KaraokeProgress, ScanProgress};
use serde::{Deserialize, Serialize};
use std::{
    fs,
    io::{BufRead, BufReader, Write},
    path::Path,
    process::{Child, ChildStdout, Command, Stdio},
    sync::Mutex,
    time::{Duration, Instant},
};
use tauri::{AppHandle, Emitter};

const IDLE: Duration = Duration::from_secs(90);
static WORKER: Mutex<Option<Worker>> = Mutex::new(None);

#[derive(Serialize)]
struct Request<'a> {
    source: &'a Path,
    vocals: Option<&'a Path>,
    lyrics: &'a GeneratedLyrics,
}

#[derive(Deserialize)]
#[serde(untagged)]
enum Event {
    Progress {
        progress: f32,
        detail: String,
        scan: Option<ScanProgress>,
    },
    Complete {
        result: GeneratedLyrics,
    },
    Failed {
        error: String,
    },
}

struct Worker {
    child: Child,
    responses: BufReader<ChildStdout>,
    last_used: Instant,
}

impl Drop for Worker {
    fn drop(&mut self) {
        let _ = self.child.kill();
        let _ = self.child.wait();
    }
}

impl Worker {
    fn start(python: &Path, ffmpeg: &Path, root: &Path) -> Result<Self, String> {
        let dir = root.join("engine");
        fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
        macro_rules! embed {
            ($($name:literal),+) => {
                $(fs::write(dir.join($name), include_bytes!(concat!("../../python/", $name)))
                    .map_err(|e| e.to_string())?;)+
            };
        }
        embed!(
            "music_alignment.py",
            "music_models.py",
            "music_phrasing.py",
            "music_cache.py",
            "music_inference.py",
            "music_recovery.py",
            "staysync_worker.py"
        );
        let mut child = Command::new(python)
            .args(["-B", "-s", "-u"])
            .arg(dir.join("staysync_worker.py"))
            .arg(ffmpeg)
            .arg(root)
            .env_remove("PYTHONPATH")
            .env("HF_HUB_OFFLINE", "1")
            .env("HF_HUB_DISABLE_PROGRESS_BARS", "1")
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .spawn()
            .map_err(|e| e.to_string())?;
        let responses = BufReader::new(child.stdout.take().ok_or("StaySync sin salida.")?);
        Ok(Self {
            child,
            responses,
            last_used: Instant::now(),
        })
    }

    fn request(
        &mut self,
        request: Request,
        mut on_progress: impl FnMut(KaraokeProgress),
    ) -> Result<GeneratedLyrics, String> {
        let input = self.child.stdin.as_mut().ok_or("StaySync sin entrada.")?;
        let mut bytes = serde_json::to_vec(&request).map_err(|e| e.to_string())?;
        bytes.push(b'\n');
        input.write_all(&bytes).map_err(|e| e.to_string())?;
        let mut line = String::new();
        loop {
            line.clear();
            if self
                .responses
                .read_line(&mut line)
                .map_err(|e| e.to_string())?
                == 0
            {
                return Err("StaySync se detuvo antes de terminar. Vuelve a intentarlo.".into());
            }
            match serde_json::from_str(&line).map_err(|_| "Respuesta de StaySync inválida.")? {
                Event::Complete { result } => return Ok(result),
                Event::Failed { error } => return Err(error),
                Event::Progress {
                    progress,
                    detail,
                    scan,
                } => on_progress(KaraokeProgress {
                    stage: "alignment".into(),
                    progress,
                    detail,
                    scan,
                    eta_ms: None,
                    note: None,
                }),
            }
        }
    }
}

// The same mutex covers the full request, so idle cleanup cannot interrupt a song.
fn reap_idle(pid: u32, timeout: Duration) {
    let mut delay = timeout;
    loop {
        std::thread::sleep(delay);
        let Ok(mut slot) = WORKER.lock() else { return };
        let Some(worker) = slot.as_ref() else { return };
        if worker.child.id() != pid {
            return;
        }
        delay = timeout.saturating_sub(worker.last_used.elapsed());
        if delay.is_zero() {
            slot.take();
            return;
        }
    }
}

pub(super) fn align(
    app: &AppHandle,
    python: &Path,
    ffmpeg: &Path,
    root: &Path,
    source: &Path,
    vocals: Option<&Path>,
    lyrics: &GeneratedLyrics,
) -> Result<GeneratedLyrics, String> {
    let mut slot = WORKER.lock().map_err(|_| "StaySync no está disponible.")?;
    if let Some(worker) = slot.as_mut() {
        if worker
            .child
            .try_wait()
            .map_err(|e| e.to_string())?
            .is_some()
        {
            slot.take();
        }
    }
    if slot.is_none() {
        let worker = Worker::start(python, ffmpeg, root)?;
        let pid = worker.child.id();
        std::thread::spawn(move || reap_idle(pid, IDLE));
        *slot = Some(worker);
    }
    let worker = slot.as_mut().ok_or("StaySync no está disponible.")?;
    let result = worker.request(
        Request {
            source,
            vocals,
            lyrics,
        },
        |event| {
            let _ = app.emit("karaoke://progress", event);
        },
    );
    worker.last_used = Instant::now();
    if result.is_err() {
        slot.take();
    }
    result
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_progress_and_rejects_unknown_responses() {
        let line = r#"{"progress":0.5,"detail":"Analizando","scan":{"pass":1,"elapsedMs":100,"totalMs":200,"line":null}}"#;
        assert!(matches!(
            serde_json::from_str(line),
            Ok(Event::Progress {
                scan: Some(ScanProgress { pass: 1, .. }),
                ..
            })
        ));
        assert!(serde_json::from_str::<Event>("{}").is_err());
        assert!(matches!(
            serde_json::from_str(r#"{"error":"invalid"}"#),
            Ok(Event::Failed { .. })
        ));
    }

    #[test]
    #[ignore = "requires a local StaySync runtime, audio and draft"]
    fn local_round_trip() {
        let path = |name| std::path::PathBuf::from(std::env::var_os(name).unwrap());
        let root = path("STAYSYNC_TEST_ROOT");
        let source = path("STAYSYNC_TEST_AUDIO");
        let vocals = std::env::var_os("STAYSYNC_TEST_VOCALS").map(std::path::PathBuf::from);
        let lyrics =
            serde_json::from_slice(&fs::read(path("STAYSYNC_TEST_DRAFT")).unwrap()).unwrap();
        let mut worker = Worker::start(
            &path("STAYSYNC_TEST_PYTHON"),
            &path("STAYSYNC_TEST_FFMPEG"),
            &root,
        )
        .unwrap();
        let mut run = || {
            let mut scans = 0;
            let result = worker
                .request(
                    Request {
                        source: &source,
                        vocals: vocals.as_deref(),
                        lyrics: &lyrics,
                    },
                    |event| {
                        if event.scan.is_some() {
                            scans += 1;
                        }
                    },
                )
                .unwrap();
            super::super::validate_music_result(&lyrics, &result).unwrap();
            (serde_json::to_vec(&result).unwrap(), scans)
        };
        let (first, _) = run();
        let (second, scans) = run();
        assert_eq!(scans, 0);
        assert_eq!(first, second);
        let pid = worker.child.id();
        worker.last_used = Instant::now();
        *WORKER.lock().unwrap() = Some(worker);
        reap_idle(pid, Duration::from_millis(10));
        assert!(WORKER.lock().unwrap().is_none());
    }
}
