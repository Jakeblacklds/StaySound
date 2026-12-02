//! Passing a song between this Mac and StaySound on a phone over the same
//! Wi‑Fi. The wire format lives in `lan_protocol`; this file owns the
//! sockets, the Bonjour advertisement and browse, and the Tauri commands and
//! events the webview drives it with.
//!
//! The webview decides (accept, import into the library); Rust only moves
//! bytes. One transfer at a time in either direction, like the phone.

use crate::lan_protocol::{self as protocol, Message, Offer};
use crate::music_library::MusicLibraryState;
use mdns_sd::{ServiceDaemon, ServiceEvent, ServiceInfo};
use serde::{Deserialize, Serialize};
use std::{
    collections::HashMap,
    fs::{self, File},
    io::{self, BufReader, BufWriter, Read, Write},
    net::{IpAddr, Shutdown, SocketAddr, TcpListener, TcpStream},
    path::{Path, PathBuf},
    sync::{mpsc, Arc, Mutex},
    thread,
    time::{Duration, Instant},
};
use tauri::{ipc::Request, AppHandle, Emitter, Manager, State};

const ANSWER_WAIT: Duration = Duration::from_secs(60);
const IMPORT_WAIT: Duration = Duration::from_secs(45);
const IDLE: Duration = Duration::from_secs(30);
const RECEIVED_FOLDER: &str = "StaySound Recibidas";
/// How long an accepted batch waits for its next song before a new knock must ask again.
const BATCH_GAP: Duration = Duration::from_secs(90);

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Peer {
    id: String,
    name: String,
    os: String,
    #[serde(skip)]
    addresses: Vec<SocketAddr>,
}

#[derive(Default)]
struct Inner {
    name: String,
    receiving: bool,
    daemon: Option<ServiceDaemon>,
    registered: Option<String>,
    port: Option<u16>,
    browsing: bool,
    peers: HashMap<String, Peer>,
    busy: bool,
    answers: HashMap<String, mpsc::Sender<bool>>,
    finishes: HashMap<String, mpsc::Sender<(bool, String, bool)>>,
    /// The socket of the transfer running now, so cancel can cut it from another thread.
    active: Option<TcpStream>,
    /// A batch the person said yes to: its next song is taken without asking.
    batch: Option<AcceptedBatch>,
}

struct AcceptedBatch {
    id: String,
    next: u32,
    until: Instant,
}

pub struct LanShare {
    device_id: String,
    inner: Arc<Mutex<Inner>>,
}

fn lock(inner: &Mutex<Inner>) -> std::sync::MutexGuard<'_, Inner> {
    inner.lock().unwrap_or_else(|poisoned| poisoned.into_inner())
}

fn random_id() -> String {
    use sha2::{Digest, Sha256};
    let seed = format!("{:?}{:?}{}", Instant::now(), thread::current().id(), std::process::id());
    let digest = Sha256::digest(seed.as_bytes());
    digest.iter().take(8).map(|b| format!("{b:02x}")).collect()
}

pub fn initialize(app: &AppHandle) -> LanShare {
    let path = app.path().app_config_dir().ok().map(|dir| dir.join("lan-device-id.txt"));
    let stored = path.as_ref().and_then(|p| fs::read_to_string(p).ok()).map(|v| v.trim().to_string());
    let device_id = match stored.filter(|v| v.len() >= 8) {
        Some(id) => id,
        None => {
            let id = random_id();
            if let Some(path) = &path {
                if let Some(parent) = path.parent() {
                    let _ = fs::create_dir_all(parent);
                }
                let _ = fs::write(path, &id);
            }
            id
        }
    };
    LanShare { device_id, inner: Arc::new(Mutex::new(Inner::default())) }
}

fn daemon(inner: &mut Inner) -> Result<ServiceDaemon, String> {
    if let Some(daemon) = &inner.daemon {
        return Ok(daemon.clone());
    }
    let daemon = ServiceDaemon::new().map_err(|e| format!("No se pudo usar la red local: {e}"))?;
    inner.daemon = Some(daemon.clone());
    Ok(daemon)
}

fn computer_name() -> String {
    std::process::Command::new("scutil")
        .args(["--get", "ComputerName"])
        .output()
        .ok()
        .and_then(|out| String::from_utf8(out.stdout).ok())
        .map(|name| name.trim().to_string())
        .filter(|name| !name.is_empty())
        .unwrap_or_else(|| "Mac".into())
}

fn music_root(app: &AppHandle) -> Option<PathBuf> {
    app.state::<MusicLibraryState>().0.lock().ok()?.clone()
}

// ---- Commands --------------------------------------------------------------

#[tauri::command]
pub fn lan_share_device_name() -> String {
    computer_name()
}

/// Makes this Mac visible to phones on the Wi‑Fi (and accepts their knocks) while enabled.
#[tauri::command]
pub fn lan_share_set_receiving(
    app: AppHandle,
    share: State<'_, LanShare>,
    enabled: bool,
    name: String,
) -> Result<(), String> {
    let mut inner = lock(&share.inner);
    let name = {
        let trimmed: String = name.trim().chars().take(40).collect();
        if trimmed.is_empty() { computer_name() } else { trimmed }
    };
    let renamed = inner.name != name;
    inner.name = name.clone();
    inner.receiving = enabled;
    let daemon = daemon(&mut inner)?;

    if (!enabled || renamed) && inner.registered.is_some() {
        if let Some(fullname) = inner.registered.take() {
            let _ = daemon.unregister(&fullname);
        }
    }
    if !enabled || inner.registered.is_some() {
        return Ok(());
    }

    let port = match inner.port {
        Some(port) => port,
        None => {
            let listener = TcpListener::bind(("0.0.0.0", 0)).map_err(|e| e.to_string())?;
            let port = listener.local_addr().map_err(|e| e.to_string())?.port();
            let state = share.inner.clone();
            let app = app.clone();
            thread::spawn(move || {
                for stream in listener.incoming().flatten() {
                    let state = state.clone();
                    let app = app.clone();
                    thread::spawn(move || receive(app, state, stream));
                }
            });
            inner.port = Some(port);
            port
        }
    };

    let short = &share.device_id[..6.min(share.device_id.len())];
    let instance: String = format!("{} {short}", name.chars().filter(|c| *c != '.').collect::<String>());
    let host = format!("staysound-{short}.local.");
    let properties: HashMap<String, String> = [
        ("v".to_string(), "1".to_string()),
        ("id".to_string(), share.device_id.clone()),
        ("name".to_string(), name),
        ("os".to_string(), "macos".to_string()),
    ]
    .into_iter()
    .collect();
    let info = ServiceInfo::new(protocol::SERVICE_TYPE, &instance, &host, "", port, properties)
        .map_err(|e| e.to_string())?
        .enable_addr_auto();
    let fullname = info.get_fullname().to_string();
    daemon.register(info).map_err(|e| format!("No se pudo anunciar en la red local: {e}"))?;
    inner.registered = Some(fullname);
    Ok(())
}

/// Starts listing StaySounds on the Wi‑Fi; the list arrives as `lan-share:peers` events.
#[tauri::command]
pub fn lan_share_start_browse(app: AppHandle, share: State<'_, LanShare>) -> Result<(), String> {
    let mut inner = lock(&share.inner);
    if inner.browsing {
        let peers: Vec<Peer> = inner.peers.values().cloned().collect();
        let _ = app.emit("lan-share:peers", peers);
        return Ok(());
    }
    let receiver = daemon(&mut inner)?.browse(protocol::SERVICE_TYPE).map_err(|e| e.to_string())?;
    inner.browsing = true;
    inner.peers.clear();
    let state = share.inner.clone();
    let own_id = share.device_id.clone();
    thread::spawn(move || {
        while let Ok(event) = receiver.recv() {
            let mut inner = lock(&state);
            if !inner.browsing {
                break;
            }
            let changed = match event {
                ServiceEvent::ServiceResolved(service) => {
                    let id = service.get_property_val_str("id").unwrap_or_default().to_string();
                    if id.is_empty() || id == own_id || service.get_property_val_str("v") != Some("1") {
                        false
                    } else if service.get_addresses_v4().iter().all(|ip| ip.is_loopback()) {
                        false
                    } else {
                        let port = service.get_port();
                        // Loopback shows up when the record echoes through this Mac; it is never the peer.
                        let addresses: Vec<SocketAddr> = service
                            .get_addresses_v4()
                            .into_iter()
                            .filter(|ip| !ip.is_loopback() && !ip.is_unspecified())
                            .map(|ip| SocketAddr::new(IpAddr::V4(ip), port))
                            .collect();
                        let name = service.get_property_val_str("name").unwrap_or("StaySound").to_string();
                        let os = service.get_property_val_str("os").unwrap_or("android").to_string();
                        // A device that re-announced under a new instance name replaces its old entry.
                        inner.peers.retain(|_, peer| peer.id != id);
                        inner.peers.insert(
                            service.get_fullname().to_string(),
                            Peer { id, name, os, addresses },
                        );
                        true
                    }
                }
                ServiceEvent::ServiceRemoved(_, fullname) => inner.peers.remove(&fullname).is_some(),
                ServiceEvent::SearchStopped(_) => break,
                _ => false,
            };
            if changed {
                let mut peers: Vec<Peer> = inner.peers.values().cloned().collect();
                peers.sort_by(|a, b| a.name.cmp(&b.name));
                let _ = app.emit("lan-share:peers", peers);
            }
        }
    });
    Ok(())
}

#[tauri::command]
pub fn lan_share_stop_browse(share: State<'_, LanShare>) {
    let mut inner = lock(&share.inner);
    if !inner.browsing {
        return;
    }
    inner.browsing = false;
    if let Some(daemon) = &inner.daemon {
        let _ = daemon.stop_browse(protocol::SERVICE_TYPE);
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct SendParams {
    peer_id: String,
    audio_path: String,
    manifest: String,
    title: String,
    artist: String,
    accent: String,
    sender: String,
    artwork_ext: Option<String>,
}

#[derive(Serialize, Clone)]
#[serde(rename_all = "camelCase")]
struct SendProgress {
    stage: &'static str,
    progress: f64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct SendResult {
    /// sent · declined · busy · noFolder · cancelled · error
    result: String,
    message: String,
}

impl SendResult {
    fn new(result: &str, message: impl Into<String>) -> Self {
        Self { result: result.into(), message: message.into() }
    }
}

/// Sends one song to `peerId`. The request body is the cover's bytes (may be
/// empty); the rest rides in the `x-staysound-share` header as URI-encoded JSON.
/// Progress arrives as `lan-share:send` events.
#[tauri::command]
pub async fn lan_share_send(
    app: AppHandle,
    share: State<'_, LanShare>,
    request: Request<'_>,
) -> Result<SendResult, String> {
    let header = request
        .headers()
        .get("x-staysound-share")
        .and_then(|value| value.to_str().ok())
        .ok_or("Faltan los datos de la canción.")?;
    let decoded = percent_decode(header).ok_or("Datos de la canción ilegibles.")?;
    let params: SendParams = serde_json::from_str(&decoded).map_err(|e| e.to_string())?;
    let artwork = match request.body() {
        tauri::ipc::InvokeBody::Raw(bytes) => bytes.clone(),
        _ => Vec::new(),
    };
    let state = share.inner.clone();
    tauri::async_runtime::spawn_blocking(move || send(app, state, params, artwork))
        .await
        .map_err(|e| e.to_string())
}

#[tauri::command]
pub fn lan_share_cancel(share: State<'_, LanShare>) {
    let mut inner = lock(&share.inner);
    // Cancelling one song of a batch stops the rest: their knocks will ask again, and be declined.
    inner.batch = None;
    if let Some(stream) = inner.active.take() {
        let _ = stream.shutdown(Shutdown::Both);
    }
}

#[tauri::command]
pub fn lan_share_answer(share: State<'_, LanShare>, offer_id: String, accept: bool) {
    if let Some(answer) = lock(&share.inner).answers.remove(&offer_id) {
        let _ = answer.send(accept);
    }
}

#[tauri::command]
pub fn lan_share_finish(share: State<'_, LanShare>, offer_id: String, ok: bool, message: String, keep: bool) {
    if let Some(finish) = lock(&share.inner).finishes.remove(&offer_id) {
        let _ = finish.send((ok, message, keep && ok));
    }
}

// ---- Sending ---------------------------------------------------------------

fn send(app: AppHandle, state: Arc<Mutex<Inner>>, params: SendParams, artwork: Vec<u8>) -> SendResult {
    let addresses = {
        let mut inner = lock(&state);
        if inner.busy {
            return SendResult::new("busy", "Ya hay una canción pasando.");
        }
        let Some(peer) = inner.peers.values().find(|peer| peer.id == params.peer_id).cloned() else {
            return SendResult::new("error", "Ese dispositivo ya no está en la red.");
        };
        inner.busy = true;
        peer.addresses
    };
    let result = send_to(&app, &state, &addresses, params, artwork);
    let mut inner = lock(&state);
    inner.busy = false;
    inner.active = None;
    result
}

fn send_to(
    app: &AppHandle,
    state: &Arc<Mutex<Inner>>,
    addresses: &[SocketAddr],
    params: SendParams,
    artwork: Vec<u8>,
) -> SendResult {
    let path = PathBuf::from(&params.audio_path);
    let audio_ext = path.extension().and_then(|e| e.to_str()).unwrap_or_default().to_ascii_lowercase();
    let Ok(file) = File::open(&path) else {
        return SendResult::new("error", "No se pudo abrir el archivo de la canción.");
    };
    let audio_len = file.metadata().map(|m| m.len()).unwrap_or(0);
    let artwork_ext = params.artwork_ext.filter(|_| !artwork.is_empty());
    let offer = Offer {
        sender: params.sender,
        title: params.title,
        artist: params.artist,
        accent: params.accent,
        audio_ext,
        artwork: if artwork_ext.is_some() { artwork.len() as u64 } else { 0 },
        artwork_ext,
        manifest: params.manifest.len() as u64,
        audio: audio_len,
        batch: None,
    };
    let Some(offer) = protocol::validate_offer(offer) else {
        return SendResult::new("error", "Ese archivo no se puede pasar (formato o tamaño).");
    };

    let Some(mut stream) = addresses
        .iter()
        .find_map(|address| TcpStream::connect_timeout(address, Duration::from_secs(4)).ok())
    else {
        return SendResult::new("error", "No se pudo conectar. ¿Están en la misma red Wi‑Fi?");
    };
    if let Ok(clone) = stream.try_clone() {
        lock(state).active = Some(clone);
    }
    let _ = stream.set_nodelay(true);
    // Long enough for the person to decide, and for the phone to file the song.
    let _ = stream.set_read_timeout(Some(ANSWER_WAIT.max(IMPORT_WAIT) + Duration::from_secs(15)));
    let _ = stream.set_write_timeout(Some(IDLE));
    let emit = |stage: &'static str, progress: f64| {
        let _ = app.emit("lan-share:send", SendProgress { stage, progress });
    };
    emit("waiting", 0.0);
    let artwork = if offer.artwork > 0 { artwork } else { Vec::new() };
    let mut last = Instant::now();
    match send_session(&mut stream, &offer, params.manifest.as_bytes(), &artwork, &mut BufReader::new(file), |stage, progress| {
        if stage != "sending" || progress >= 1.0 || last.elapsed() > Duration::from_millis(120) {
            last = Instant::now();
            emit(stage, progress);
        }
    }) {
        Ok(Outcome::Delivered(message)) => SendResult::new("sent", message),
        Ok(Outcome::Declined(reason)) => match reason.as_deref() {
            Some("busy") => SendResult::new("busy", "Está pasando otra canción ahora."),
            Some("noFolder") => SendResult::new("noFolder", "No tiene una carpeta de música elegida."),
            _ => SendResult::new("declined", "Dijo que ahora no."),
        },
        Ok(Outcome::Failed(message)) => SendResult::new("error", message),
        Err(_) if lock(state).active.is_none() => SendResult::new("cancelled", ""),
        Err(error) if error.kind() == io::ErrorKind::WouldBlock || error.kind() == io::ErrorKind::TimedOut => {
            SendResult::new("error", "No respondió a tiempo.")
        }
        Err(_) => SendResult::new("error", "Se cortó la transferencia. Intenta de nuevo."),
    }
}

pub enum Outcome {
    Delivered(String),
    Declined(Option<String>),
    Failed(String),
}

/// The sender's half of a session, over any stream (a socket, or a pipe in tests).
pub fn send_session<S: Read + Write>(
    stream: &mut S,
    offer: &Offer,
    manifest: &[u8],
    artwork: &[u8],
    audio: &mut impl Read,
    mut progress: impl FnMut(&'static str, f64),
) -> io::Result<Outcome> {
    stream.write_all(protocol::MAGIC)?;
    protocol::write_message(stream, &Message::Offer(offer.clone()))?;
    match protocol::read_message(stream)? {
        Message::Answer { accepted: true, .. } => {}
        Message::Answer { accepted: false, reason } => return Ok(Outcome::Declined(reason)),
        _ => return Ok(Outcome::Failed("Respondió algo inesperado.".into())),
    }
    let total = offer.total().max(1) as f64;
    let mut sent = 0u64;
    progress("sending", 0.0);
    stream.write_all(manifest)?;
    stream.write_all(artwork)?;
    sent += (manifest.len() + artwork.len()) as u64;
    protocol::copy_exact(audio, stream, offer.audio, |n| {
        sent += n;
        progress("sending", sent as f64 / total);
    })?;
    stream.flush()?;
    progress("saving", 1.0);
    match protocol::read_message(stream)? {
        Message::Ack { ok: true, message } => Ok(Outcome::Delivered(message)),
        Message::Ack { ok: false, message } => Ok(Outcome::Failed(if message.is_empty() {
            "No pudo guardarla.".into()
        } else {
            message
        })),
        _ => Ok(Outcome::Failed("Respondió algo inesperado.".into())),
    }
}

// ---- Receiving -------------------------------------------------------------

#[derive(Serialize, Clone)]
#[serde(rename_all = "camelCase")]
struct OfferEvent {
    offer_id: String,
    sender: String,
    title: String,
    artist: String,
    accent: String,
    /// Place in its batch (0-based) and the batch size; 0 of 1 for a single song.
    index: u32,
    count: u32,
    /// A later song of a batch already accepted: the webview shows it receiving, no question.
    auto: bool,
}

#[derive(Serialize, Clone)]
#[serde(rename_all = "camelCase")]
struct IncomingEvent {
    offer_id: String,
    /// receiving · saving · failed
    stage: &'static str,
    progress: f64,
    message: String,
}

#[derive(Serialize, Clone)]
#[serde(rename_all = "camelCase")]
struct ReceivedEvent {
    offer_id: String,
    sender: String,
    manifest: String,
    audio_path: String,
    artwork_path: Option<String>,
}

fn unique_path(dir: &Path, name: &str) -> PathBuf {
    let candidate = dir.join(name);
    if !candidate.exists() {
        return candidate;
    }
    let (stem, ext) = name.rsplit_once('.').unwrap_or((name, ""));
    (2..).map(|n| dir.join(format!("{stem} ({n}).{ext}"))).find(|p| !p.exists()).unwrap_or(candidate)
}

fn receive(app: AppHandle, state: Arc<Mutex<Inner>>, mut stream: TcpStream) {
    let _ = stream.set_read_timeout(Some(Duration::from_secs(10)));
    let _ = stream.set_write_timeout(Some(IDLE));
    let offer = match protocol::read_magic(&mut stream).and_then(|_| protocol::read_message(&mut stream)) {
        Ok(Message::Offer(offer)) => offer,
        _ => return,
    };
    let decline = |stream: &mut TcpStream, reason: &str| {
        let _ = protocol::write_message(stream, &Message::Answer { accepted: false, reason: Some(reason.into()) });
    };

    let offer_id = random_id();
    let (answer_tx, answer_rx) = mpsc::channel();
    let continuing;
    {
        let mut inner = lock(&state);
        if !inner.receiving || inner.busy {
            return decline(&mut stream, "busy");
        }
        let accepted = inner.batch.as_ref().filter(|b| b.until > Instant::now());
        continuing = match (&offer.batch, accepted) {
            (Some(batch), Some(open)) => open.id == batch.id && open.next == batch.index,
            _ => false,
        };
        // A later song of a batch nobody accepted (or out of order) never asks on its own.
        if !continuing && offer.batch.as_ref().is_some_and(|b| b.index > 0) {
            return decline(&mut stream, "declined");
        }
        if !continuing {
            inner.batch = None;
        }
        inner.busy = true;
        inner.answers.insert(offer_id.clone(), answer_tx);
    }
    let release = |state: &Arc<Mutex<Inner>>| {
        let mut inner = lock(state);
        inner.busy = false;
        inner.active = None;
        inner.answers.remove(&offer_id);
        inner.finishes.remove(&offer_id);
    };
    let Some(root) = music_root(&app) else {
        release(&state);
        return decline(&mut stream, "noFolder");
    };

    let _ = app.emit("lan-share:offer", OfferEvent {
        offer_id: offer_id.clone(),
        sender: offer.sender.clone(),
        title: offer.title.clone(),
        artist: offer.artist.clone(),
        accent: offer.accent.clone(),
        index: offer.batch.as_ref().map_or(0, |b| b.index),
        count: offer.batch.as_ref().map_or(1, |b| b.count),
        auto: continuing,
    });
    if !continuing && answer_rx.recv_timeout(ANSWER_WAIT) != Ok(true) {
        release(&state);
        let _ = app.emit("lan-share:offer-closed", offer_id.clone());
        return decline(&mut stream, "declined");
    }
    // The sender waits for this yes before a byte of the song moves.
    if protocol::write_message(&mut stream, &Message::Answer { accepted: true, reason: None }).is_err() {
        release(&state);
        let _ = app.emit("lan-share:incoming", IncomingEvent {
            offer_id: offer_id.clone(),
            stage: "failed",
            progress: 0.0,
            message: "Se perdió la conexión con el teléfono.".into(),
        });
        return;
    }
    if let Ok(clone) = stream.try_clone() {
        lock(&state).active = Some(clone);
    }

    let incoming = |stage: &'static str, progress: f64, message: &str| {
        let _ = app.emit("lan-share:incoming", IncomingEvent {
            offer_id: offer_id.clone(),
            stage,
            progress,
            message: message.into(),
        });
    };
    let folder = root.join(RECEIVED_FOLDER);
    let audio_path = unique_path(&folder, &protocol::file_name(&offer.title, &offer.artist, &offer.audio_ext));
    let artwork_path = offer.artwork_ext.as_ref().map(|ext| audio_path.with_extension(ext));
    let mut last = Instant::now();
    let received = fs::create_dir_all(&folder).and_then(|_| {
        receive_session(&mut stream, &offer, &audio_path, artwork_path.as_deref(), |progress| {
            if progress >= 1.0 || last.elapsed() > Duration::from_millis(120) {
                last = Instant::now();
                incoming("receiving", progress, "");
            }
        })
    });
    let manifest = match received {
        Ok(manifest) => manifest,
        Err(_) => {
            let cancelled = lock(&state).active.is_none();
            incoming("failed", 0.0, if cancelled { "" } else { "Se cortó la transferencia. Pídele que lo intente de nuevo." });
            release(&state);
            return;
        }
    };

    incoming("saving", 1.0, "");
    let (finish_tx, finish_rx) = mpsc::channel();
    lock(&state).finishes.insert(offer_id.clone(), finish_tx);
    let _ = app.emit("lan-share:received", ReceivedEvent {
        offer_id: offer_id.clone(),
        sender: offer.sender.clone(),
        manifest,
        audio_path: audio_path.to_string_lossy().into_owned(),
        artwork_path: artwork_path.as_ref().filter(|p| p.exists()).map(|p| p.to_string_lossy().into_owned()),
    });
    let (ok, message, keep) = finish_rx
        .recv_timeout(IMPORT_WAIT)
        .unwrap_or((false, "No se pudo añadir a la biblioteca.".into(), false));
    if !keep {
        let _ = fs::remove_file(&audio_path);
        if let Some(path) = &artwork_path {
            let _ = fs::remove_file(path);
        }
    }
    let _ = protocol::write_message(&mut stream, &Message::Ack { ok, message });
    {
        let mut inner = lock(&state);
        inner.batch = match &offer.batch {
            Some(batch) if ok && !batch.is_last() => Some(AcceptedBatch {
                id: batch.id.clone(),
                next: batch.index + 1,
                until: Instant::now() + BATCH_GAP,
            }),
            _ => None,
        };
    }
    release(&state);
}

/// The receiver's half after it said yes: writes the audio and cover to their
/// final paths (via `.part` files) and returns the manifest text.
pub fn receive_session(
    stream: &mut impl Read,
    offer: &Offer,
    audio_path: &Path,
    artwork_path: Option<&Path>,
    mut progress: impl FnMut(f64),
) -> io::Result<String> {
    let total = offer.total().max(1) as f64;
    let mut got = 0u64;
    let mut manifest = Vec::with_capacity(offer.manifest as usize);
    protocol::copy_exact(stream, &mut manifest, offer.manifest, |n| got += n)?;
    let manifest = String::from_utf8(manifest).map_err(|_| io::Error::new(io::ErrorKind::InvalidData, "manifest"))?;

    let part = |path: &Path| path.with_extension(format!(
        "{}.part",
        path.extension().and_then(|e| e.to_str()).unwrap_or_default()
    ));
    let write_part = |stream: &mut dyn Read, path: &Path, length: u64, got: &mut u64, progress: &mut dyn FnMut(f64)| -> io::Result<()> {
        let partial = part(path);
        let result = File::create(&partial).and_then(|file| {
            let mut out = BufWriter::new(file);
            protocol::copy_exact(stream, &mut out, length, |n| {
                *got += n;
                progress(*got as f64 / total);
            })?;
            out.flush()
        });
        match result {
            Ok(()) => fs::rename(&partial, path),
            Err(error) => {
                let _ = fs::remove_file(&partial);
                Err(error)
            }
        }
    };

    if offer.artwork > 0 {
        match artwork_path {
            Some(path) => write_part(stream, path, offer.artwork, &mut got, &mut progress)?,
            None => protocol::copy_exact(stream, &mut io::sink(), offer.artwork, |n| got += n)?,
        }
    }
    if let Err(error) = write_part(stream, audio_path, offer.audio, &mut got, &mut progress) {
        if let Some(path) = artwork_path {
            let _ = fs::remove_file(path);
        }
        return Err(error);
    }
    Ok(manifest)
}

fn percent_decode(value: &str) -> Option<String> {
    let bytes = value.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' {
            let hex = std::str::from_utf8(bytes.get(i + 1..i + 3)?).ok()?;
            out.push(u8::from_str_radix(hex, 16).ok()?);
            i += 3;
        } else {
            out.push(bytes[i]);
            i += 1;
        }
    }
    String::from_utf8(out).ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn offer(manifest: &str, artwork: &[u8], audio: &[u8]) -> Offer {
        Offer {
            sender: "Teléfono".into(),
            title: "Canción".into(),
            artist: "Lía".into(),
            accent: "#112233".into(),
            audio_ext: "flac".into(),
            artwork_ext: if artwork.is_empty() { None } else { Some("jpg".into()) },
            manifest: manifest.len() as u64,
            artwork: artwork.len() as u64,
            audio: audio.len() as u64,
            batch: None,
        }
    }

    fn temp_dir(name: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!("staysound-lan-{name}-{}", random_id()));
        fs::create_dir_all(&dir).unwrap();
        dir
    }

    /// A whole session over a real loopback socket: offer, yes, bytes, ack.
    #[test]
    fn a_song_crosses_a_socket_whole() {
        let audio: Vec<u8> = (0..300_000u32).map(|i| (i % 251) as u8).collect();
        let artwork = vec![9u8; 4321];
        let manifest = r#"{"v":1,"track":{"title":"Canción"}}"#;
        let dir = temp_dir("whole");
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let address = listener.local_addr().unwrap();

        let receiver_dir = dir.clone();
        let receiver = thread::spawn(move || {
            let (mut stream, _) = listener.accept().unwrap();
            protocol::read_magic(&mut stream).unwrap();
            let Message::Offer(offer) = protocol::read_message(&mut stream).unwrap() else { panic!("offer") };
            protocol::write_message(&mut stream, &Message::Answer { accepted: true, reason: None }).unwrap();
            let audio_path = receiver_dir.join("a.flac");
            let artwork_path = receiver_dir.join("a.jpg");
            let mut last = 0.0;
            let manifest = receive_session(&mut stream, &offer, &audio_path, Some(&artwork_path), |p| last = p).unwrap();
            protocol::write_message(&mut stream, &Message::Ack { ok: true, message: "Lista".into() }).unwrap();
            (manifest, last)
        });

        let mut stream = TcpStream::connect(address).unwrap();
        let mut stages = Vec::new();
        let outcome = send_session(&mut stream, &offer(manifest, &artwork, &audio), manifest.as_bytes(), &artwork,
            &mut io::Cursor::new(audio.clone()), |stage, _| stages.push(stage)).unwrap();
        assert!(matches!(outcome, Outcome::Delivered(ref m) if m == "Lista"));
        let (received_manifest, last) = receiver.join().unwrap();
        assert_eq!(received_manifest, manifest);
        assert_eq!(last, 1.0);
        assert_eq!(fs::read(dir.join("a.flac")).unwrap(), audio);
        assert_eq!(fs::read(dir.join("a.jpg")).unwrap(), artwork);
        assert!(!dir.join("a.flac.part").exists());
        assert_eq!(stages.last(), Some(&"saving"));
        let _ = fs::remove_dir_all(dir);
    }

    #[test]
    fn a_declined_offer_moves_no_audio() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let address = listener.local_addr().unwrap();
        let receiver = thread::spawn(move || {
            let (mut stream, _) = listener.accept().unwrap();
            protocol::read_magic(&mut stream).unwrap();
            protocol::read_message(&mut stream).unwrap();
            protocol::write_message(&mut stream, &Message::Answer { accepted: false, reason: Some("noFolder".into()) }).unwrap();
            let mut rest = Vec::new();
            let _ = stream.read_to_end(&mut rest);
            rest.len()
        });
        let mut stream = TcpStream::connect(address).unwrap();
        let audio = vec![1u8; 50_000];
        let outcome = send_session(&mut stream, &offer("{}", &[], &audio), b"{}", &[], &mut io::Cursor::new(audio), |_, _| {}).unwrap();
        drop(stream);
        assert!(matches!(outcome, Outcome::Declined(Some(ref r)) if r == "noFolder"));
        assert_eq!(receiver.join().unwrap(), 0);
    }

    #[test]
    fn a_cut_transfer_leaves_no_files() {
        let dir = temp_dir("cut");
        let full = offer("{}", &[5u8; 10], &[1u8; 1000]);
        let mut short = Vec::new();
        short.extend_from_slice(b"{}");
        short.extend_from_slice(&[5u8; 10]);
        short.extend_from_slice(&[1u8; 400]);
        let audio = dir.join("x.flac");
        let artwork = dir.join("x.jpg");
        assert!(receive_session(&mut io::Cursor::new(short), &full, &audio, Some(&artwork), |_| {}).is_err());
        assert!(!audio.exists() && !artwork.exists() && !dir.join("x.flac.part").exists());
        let _ = fs::remove_dir_all(dir);
    }

    #[test]
    fn decodes_the_share_header() {
        assert_eq!(percent_decode("%7B%22t%22%3A%22Coraz%C3%B3n%22%7D").unwrap(), r#"{"t":"Corazón"}"#);
        assert!(percent_decode("%ZZ").is_none());
    }
}
