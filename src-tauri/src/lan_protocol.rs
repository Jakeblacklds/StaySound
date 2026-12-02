//! The wire format for passing a song between StaySounds on the same Wi‑Fi:
//! the Mac and Android phones. Android ↔ Android keeps Nearby Connections;
//! this is the path a computer can take part in.
//!
//! Discovery is DNS-SD (`_staysound._tcp`, TXT `v`, `id`, `name`, `os`).
//! A session is one TCP connection from the sender to the receiver:
//!
//! 1. sender → `SSL1` magic, then an `offer` frame naming the song and the
//!    byte length of each part, so the receiver decides before audio moves;
//! 2. receiver → `answer` frame (accepted, or why not);
//! 3. sender → manifest, artwork and audio bytes, back to back, raw;
//! 4. receiver → `ack` frame once the song is in its library.
//!
//! Several songs are one session each, tied by the offer's `batch` (id,
//! index, count): the receiver answers the first and takes the rest of the
//! same batch, in order, without asking again.
//!
//! A frame is a 4-byte big-endian length then that much UTF-8 JSON. The
//! Kotlin side is `modules/nearby-share/.../LanProtocol.kt`; both read
//! `modules/nearby-share/lan-protocol-golden.json` in their tests.

use serde::{Deserialize, Serialize};
use std::io::{self, Read, Write};

pub const SERVICE_TYPE: &str = "_staysound._tcp.local.";
pub const MAGIC: &[u8; 4] = b"SSL1";
pub const MAX_FRAME_BYTES: u32 = 64 * 1024;
pub const MAX_AUDIO_BYTES: u64 = 600 * 1024 * 1024;
pub const MAX_MANIFEST_BYTES: u64 = 4 * 1024 * 1024;
pub const MAX_ARTWORK_BYTES: u64 = 12 * 1024 * 1024;
/// What both apps can play. Android's ShareProtocol.AUDIO_EXTENSIONS is the same set.
pub const AUDIO_EXTENSIONS: &[&str] = &["flac", "mp3", "m4a", "aac", "alac", "ogg", "opus", "wav"];
pub const ARTWORK_EXTENSIONS: &[&str] = &["jpg", "jpeg", "png", "webp"];
/// The most songs one batch carries. Android's ShareProtocol.MAX_BATCH is the same.
pub const MAX_BATCH: u32 = 500;

/// Places a song inside a batch of `count`; `index` counts from 0.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct Batch {
    pub id: String,
    pub index: u32,
    pub count: u32,
}

impl Batch {
    pub fn is_last(&self) -> bool {
        self.index + 1 >= self.count
    }
}

fn validate_batch(batch: Batch) -> Option<Batch> {
    let id_ok = (1..=32).contains(&batch.id.len()) && batch.id.chars().all(|c| c.is_ascii_digit() || c.is_ascii_lowercase());
    (id_ok && (1..=MAX_BATCH).contains(&batch.count) && batch.index < batch.count).then_some(batch)
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Offer {
    pub sender: String,
    pub title: String,
    pub artist: String,
    /// `#rrggbb`, the colour the receiver's sheet takes.
    pub accent: String,
    pub audio_ext: String,
    pub artwork_ext: Option<String>,
    pub manifest: u64,
    pub artwork: u64,
    pub audio: u64,
    #[serde(default)]
    pub batch: Option<Batch>,
}

impl Offer {
    pub fn total(&self) -> u64 {
        self.manifest + self.artwork + self.audio
    }
}

#[derive(Clone, Debug, PartialEq)]
pub enum Message {
    Offer(Offer),
    Answer { accepted: bool, reason: Option<String> },
    Ack { ok: bool, message: String },
}

fn clean(value: &str, limit: usize) -> String {
    value
        .chars()
        .filter(|c| !c.is_control())
        .take(limit)
        .collect::<String>()
        .trim()
        .to_string()
}

/// Rejects anything that is not a song this app can store, before a byte of it moves.
pub fn validate_offer(offer: Offer) -> Option<Offer> {
    let audio_ext = offer.audio_ext.to_ascii_lowercase();
    if !AUDIO_EXTENSIONS.contains(&audio_ext.as_str()) {
        return None;
    }
    let artwork_ext = offer
        .artwork_ext
        .map(|ext| ext.to_ascii_lowercase())
        .filter(|ext| ARTWORK_EXTENSIONS.contains(&ext.as_str()));
    if artwork_ext.is_none() && offer.artwork > 0 {
        return None;
    }
    if offer.manifest == 0 || offer.manifest > MAX_MANIFEST_BYTES || offer.audio == 0
        || offer.audio > MAX_AUDIO_BYTES || offer.artwork > MAX_ARTWORK_BYTES
    {
        return None;
    }
    let title = clean(&offer.title, 200);
    if title.is_empty() {
        return None;
    }
    let accent = if offer.accent.len() == 7
        && offer.accent.starts_with('#')
        && offer.accent[1..].chars().all(|c| c.is_ascii_hexdigit())
    {
        offer.accent.to_ascii_lowercase()
    } else {
        "#8b7cf6".to_string()
    };
    let sender = clean(&offer.sender, 40);
    let batch = match offer.batch {
        Some(batch) => Some(validate_batch(batch)?),
        None => None,
    };
    Some(Offer {
        sender: if sender.is_empty() { "Alguien".into() } else { sender },
        title,
        artist: clean(&offer.artist, 200),
        accent,
        audio_ext,
        artwork: if artwork_ext.is_some() { offer.artwork } else { 0 },
        artwork_ext,
        manifest: offer.manifest,
        audio: offer.audio,
        batch,
    })
}

/// Key order is fixed so the golden bytes are the same from Rust and Kotlin.
pub fn encode(message: &Message) -> Vec<u8> {
    let q = |value: &str| serde_json::to_string(value).unwrap_or_else(|_| "\"\"".into());
    let body = match message {
        Message::Offer(o) => format!(
            r#"{{"v":1,"kind":"offer","sender":{},"title":{},"artist":{},"accent":{},"audioExt":{},"artworkExt":{},"manifest":{},"artwork":{},"audio":{}{}}}"#,
            q(&o.sender), q(&o.title), q(&o.artist), q(&o.accent), q(&o.audio_ext),
            o.artwork_ext.as_deref().map_or("null".to_string(), q), o.manifest, o.artwork, o.audio,
            o.batch.as_ref().map_or(String::new(), |b| format!(r#","batch":{{"id":{},"index":{},"count":{}}}"#, q(&b.id), b.index, b.count))
        ),
        Message::Answer { accepted, reason } => match reason {
            Some(reason) => format!(r#"{{"v":1,"kind":"answer","accepted":{accepted},"reason":{}}}"#, q(reason)),
            None => format!(r#"{{"v":1,"kind":"answer","accepted":{accepted}}}"#),
        },
        Message::Ack { ok, message } => format!(r#"{{"v":1,"kind":"ack","ok":{ok},"message":{}}}"#, q(message)),
    }
    .into_bytes();
    let mut frame = (body.len() as u32).to_be_bytes().to_vec();
    frame.extend(body);
    frame
}

pub fn decode(body: &[u8]) -> Option<Message> {
    let value: serde_json::Value = serde_json::from_slice(body).ok()?;
    if value.get("v")?.as_i64()? != 1 {
        return None;
    }
    let text = |key: &str| value.get(key).and_then(|v| v.as_str()).unwrap_or_default().to_string();
    let number = |key: &str| value.get(key).and_then(|v| v.as_u64());
    match value.get("kind")?.as_str()? {
        "offer" => validate_offer(Offer {
            sender: text("sender"),
            title: text("title"),
            artist: text("artist"),
            accent: text("accent"),
            audio_ext: text("audioExt"),
            artwork_ext: value.get("artworkExt").and_then(|v| v.as_str()).map(str::to_string),
            manifest: number("manifest")?,
            artwork: number("artwork").unwrap_or(0),
            audio: number("audio")?,
            batch: match value.get("batch") {
                None | Some(serde_json::Value::Null) => None,
                Some(batch) => Some(Batch {
                    id: batch.get("id")?.as_str()?.to_string(),
                    index: u32::try_from(batch.get("index")?.as_u64()?).ok()?,
                    count: u32::try_from(batch.get("count")?.as_u64()?).ok()?,
                }),
            },
        })
        .map(Message::Offer),
        "answer" => Some(Message::Answer {
            accepted: value.get("accepted")?.as_bool()?,
            reason: value.get("reason").and_then(|v| v.as_str()).map(str::to_string),
        }),
        "ack" => Some(Message::Ack {
            ok: value.get("ok")?.as_bool()?,
            message: text("message"),
        }),
        _ => None,
    }
}

pub fn write_message(stream: &mut impl Write, message: &Message) -> io::Result<()> {
    stream.write_all(&encode(message))?;
    stream.flush()
}

pub fn read_message(stream: &mut impl Read) -> io::Result<Message> {
    let mut length = [0u8; 4];
    stream.read_exact(&mut length)?;
    let length = u32::from_be_bytes(length);
    if length == 0 || length > MAX_FRAME_BYTES {
        return Err(io::Error::new(io::ErrorKind::InvalidData, "frame size"));
    }
    let mut body = vec![0u8; length as usize];
    stream.read_exact(&mut body)?;
    decode(&body).ok_or_else(|| io::Error::new(io::ErrorKind::InvalidData, "not a StaySound message"))
}

pub fn read_magic(stream: &mut impl Read) -> io::Result<()> {
    let mut magic = [0u8; 4];
    stream.read_exact(&mut magic)?;
    if &magic != MAGIC {
        return Err(io::Error::new(io::ErrorKind::InvalidData, "magic"));
    }
    Ok(())
}

/// Copies exactly `length` bytes, calling `progress` with the running count.
pub fn copy_exact(
    from: &mut (impl Read + ?Sized),
    to: &mut (impl Write + ?Sized),
    length: u64,
    mut progress: impl FnMut(u64),
) -> io::Result<()> {
    let mut buffer = vec![0u8; 64 * 1024];
    let mut left = length;
    while left > 0 {
        let want = left.min(buffer.len() as u64) as usize;
        let read = from.read(&mut buffer[..want])?;
        if read == 0 {
            return Err(io::Error::new(io::ErrorKind::UnexpectedEof, "cut short"));
        }
        to.write_all(&buffer[..read])?;
        left -= read as u64;
        progress(read as u64);
    }
    Ok(())
}

/// "Artist - Title.flac", safe on any filesystem; never empty.
pub fn file_name(title: &str, artist: &str, extension: &str) -> String {
    let tidy = |value: &str| {
        clean(value, 200)
            .chars()
            .map(|c| if "\\/:*?\"<>|".contains(c) { ' ' } else { c })
            .collect::<String>()
            .split_whitespace()
            .collect::<Vec<_>>()
            .join(" ")
    };
    let parts: Vec<String> = [tidy(artist), tidy(title)].into_iter().filter(|p| !p.is_empty()).collect();
    let mut base = if parts.is_empty() { "Canción compartida".to_string() } else { parts.join(" - ") };
    if base.len() > 120 {
        let mut end = 120;
        while !base.is_char_boundary(end) {
            end -= 1;
        }
        base.truncate(end);
    }
    let base = base.trim_matches(|c: char| c == '.' || c.is_whitespace());
    format!("{}.{extension}", if base.is_empty() { "Canción compartida" } else { base })
}

#[cfg(test)]
mod tests {
    use super::*;

    const GOLDEN: &str = include_str!("../../modules/nearby-share/lan-protocol-golden.json");

    fn golden() -> serde_json::Value {
        serde_json::from_str(GOLDEN).unwrap()
    }

    fn hex(value: &str) -> Vec<u8> {
        (0..value.len()).step_by(2).map(|i| u8::from_str_radix(&value[i..i + 2], 16).unwrap()).collect()
    }

    fn golden_offer() -> Offer {
        serde_json::from_value(golden()["offer"].clone()).unwrap()
    }

    #[test]
    fn encodes_the_golden_frames() {
        let g = golden();
        assert_eq!(MAGIC.to_vec(), hex(g["magicHex"].as_str().unwrap()));
        assert_eq!(encode(&Message::Offer(golden_offer())), hex(g["offerFrameHex"].as_str().unwrap()));
        assert_eq!(
            encode(&Message::Answer { accepted: false, reason: Some(g["answerDeclinedReason"].as_str().unwrap().into()) }),
            hex(g["answerDeclinedFrameHex"].as_str().unwrap())
        );
        assert_eq!(
            encode(&Message::Ack { ok: true, message: g["ackMessage"].as_str().unwrap().into() }),
            hex(g["ackFrameHex"].as_str().unwrap())
        );
    }

    #[test]
    fn encodes_and_decodes_the_golden_batch_offer() {
        let g = golden();
        let batch: Batch = serde_json::from_value(g["batch"].clone()).unwrap();
        let offer = Offer { batch: Some(batch), ..golden_offer() };
        let frame = hex(g["batchOfferFrameHex"].as_str().unwrap());
        assert_eq!(encode(&Message::Offer(offer.clone())), frame);
        assert_eq!(read_message(&mut io::Cursor::new(frame)).unwrap(), Message::Offer(offer));
    }

    #[test]
    fn rejects_a_batch_that_does_not_add_up() {
        let batch = Batch { id: "b7f3a1c2".into(), index: 2, count: 12 };
        let base = golden_offer();
        assert!(validate_offer(Offer { batch: Some(Batch { index: 12, ..batch.clone() }), ..base.clone() }).is_none());
        assert!(validate_offer(Offer { batch: Some(Batch { id: "../x".into(), ..batch.clone() }), ..base.clone() }).is_none());
        assert!(validate_offer(Offer { batch: Some(Batch { count: MAX_BATCH + 1, ..batch }), ..base }).is_none());
    }

    #[test]
    fn decodes_the_golden_frames() {
        let g = golden();
        let mut offer = io::Cursor::new(hex(g["offerFrameHex"].as_str().unwrap()));
        assert_eq!(read_message(&mut offer).unwrap(), Message::Offer(golden_offer()));
        let mut ack = io::Cursor::new(hex(g["ackFrameHex"].as_str().unwrap()));
        assert_eq!(read_message(&mut ack).unwrap(), Message::Ack { ok: true, message: "Lista número 1".into() });
    }

    #[test]
    fn rejects_what_is_not_a_song() {
        let base = golden_offer();
        assert!(validate_offer(Offer { audio_ext: "exe".into(), ..base.clone() }).is_none());
        assert!(validate_offer(Offer { audio: MAX_AUDIO_BYTES + 1, ..base.clone() }).is_none());
        assert!(validate_offer(Offer { title: "  \u{7}".into(), ..base.clone() }).is_none());
        assert!(validate_offer(Offer { artwork_ext: Some("gif".into()), ..base.clone() }).is_none());
        let tidy = validate_offer(Offer { accent: "red".into(), sender: "".into(), artwork_ext: None, artwork: 0, ..base }).unwrap();
        assert_eq!(tidy.accent, "#8b7cf6");
        assert_eq!(tidy.sender, "Alguien");
    }

    #[test]
    fn rejects_oversized_or_foreign_frames() {
        let mut huge = io::Cursor::new((MAX_FRAME_BYTES + 1).to_be_bytes().to_vec());
        assert!(read_message(&mut huge).is_err());
        let body = br#"{"v":2,"kind":"ack","ok":true}"#;
        let mut frame = (body.len() as u32).to_be_bytes().to_vec();
        frame.extend_from_slice(body);
        assert!(read_message(&mut io::Cursor::new(frame)).is_err());
        assert!(read_magic(&mut io::Cursor::new(b"HTTP".to_vec())).is_err());
    }

    #[test]
    fn names_files_safely() {
        assert_eq!(file_name("Mi/canción?", "Lía", "flac"), "Lía - Mi canción.flac");
        assert_eq!(file_name("", "", "mp3"), "Canción compartida.mp3");
        assert!(file_name(&"á".repeat(200), "", "m4a").len() <= 125);
    }

    #[test]
    fn copies_exactly_and_notices_a_cut() {
        let mut out = Vec::new();
        let mut seen = 0;
        copy_exact(&mut io::Cursor::new(vec![7u8; 200_000]), &mut out, 150_000, |n| seen += n).unwrap();
        assert_eq!((out.len(), seen), (150_000, 150_000));
        assert!(copy_exact(&mut io::Cursor::new(vec![0u8; 10]), &mut Vec::new(), 11, |_| {}).is_err());
    }
}
