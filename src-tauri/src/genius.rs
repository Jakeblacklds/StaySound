//! Community lyric translations from Genius, ahead of machine translation.
//!
//! Google's keyless endpoint splits a newline-joined batch back into one sentence
//! per line, so a line that finishes the previous one is translated on its own.
//! Genius publishes people's translations as songs of their own whose lines mirror
//! the original page section by section; the original page is the bridge that
//! lines a translation up with the lyric lines we show. Lines with no convincing
//! match stay `None` and fall through to machine translation in am-lyrics.
//!
//! This runs here rather than in the webview because Genius sends no CORS headers.
//! The pure half is the same code as KaraokeView's GeniusLyrics.kt; both are tested
//! against `modules/karaoke-view/genius-translation-golden.json`.

use serde::Serialize;
use std::collections::HashMap;
use std::sync::{Mutex, OnceLock};
use std::time::Duration;

const GENIUS: &str = "https://genius.com";
const USER_AGENT: &str = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0 Safari/537.36";
const MIN_SIMILARITY: f64 = 0.6;
const CACHE_SIZE: usize = 24;

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct GeniusTranslation {
    /// One entry per requested line; `None` where Genius has nothing that lines up.
    lines: Vec<Option<String>>,
    /// The language the lines are in: the target, or the fallback for lyrics already in the target.
    language: String,
}

#[derive(Debug, Clone, PartialEq)]
struct Hit {
    id: u64,
    title: String,
    artist: String,
}

/// Every line inside the page's lyric containers, section headers like "[Chorus]" included.
fn lyric_lines(html: &str) -> Vec<String> {
    let mut out = String::new();
    let mut depth = 0usize;
    let mut skip = 0usize;
    let mut i = 0usize;
    while i < html.len() {
        if html.as_bytes()[i] == b'<' {
            let Some(rel) = html[i..].find('>') else { break };
            let end = i + rel;
            let raw = &html[i + 1..end];
            i = end + 1;
            let close = raw.starts_with('/');
            let body = if close { &raw[1..] } else { raw };
            let name: String = body
                .chars()
                .take_while(|c| c.is_ascii_alphanumeric())
                .collect::<String>()
                .to_ascii_lowercase();
            let self_closing = body.trim_end().ends_with('/');
            if depth == 0 {
                if !close && name == "div" && body.contains("data-lyrics-container=\"true\"") {
                    depth = 1;
                    out.push('\n');
                }
                continue;
            }
            if name == "br" {
                out.push('\n');
                continue;
            }
            if name == "div" && !self_closing {
                if close {
                    if skip == depth {
                        skip = 0;
                    }
                    depth -= 1;
                } else {
                    depth += 1;
                    // Contributor credits, translation menus and ads sit inside the containers.
                    if skip == 0 && body.contains("data-exclude-from-selection=\"true\"") {
                        skip = depth;
                    }
                }
            }
        } else {
            let end = html[i..].find('<').map_or(html.len(), |rel| i + rel);
            if depth > 0 && skip == 0 {
                out.push_str(&html[i..end]);
            }
            i = end;
        }
    }
    unescape(&out)
        .split('\n')
        .map(str::trim)
        .filter(|line| !line.is_empty())
        .map(str::to_string)
        .collect()
}

/// The first hit by the same artist with the same title, ignoring "(Remix)"-style suffixes.
fn pick_song(hits: &[Hit], title: &str, artist: &str) -> Option<u64> {
    let wanted = normalize(artist);
    if wanted.is_empty() {
        return None;
    }
    hits.iter()
        // "Genius English Translations" and friends publish the translations themselves.
        .filter(|hit| !hit.artist.starts_with("Genius "))
        .find(|hit| {
            let found = normalize(&hit.artist);
            !found.is_empty()
                && (wanted.contains(&found) || found.contains(&wanted))
                && similarity(&clean_title(&hit.title), &clean_title(title)) >= 0.8
        })
        .map(|hit| hit.id)
}

/// Translation for each of `synced`, taken from the Genius `original` / `translated` page pair.
fn align(synced: &[String], original: &[String], translated: &[String]) -> Vec<Option<String>> {
    let pairs = pairs(original, translated);
    let (n, m) = (synced.len(), pairs.len());
    // A global, order-keeping alignment: repeated choruses map to their own repeat, and a
    // line that lines up badly can't drag every later line one place off.
    let mut best = vec![vec![0.0f64; m + 1]; n + 1];
    let mut step = vec![vec![b's'; m + 1]; n + 1];
    for i in (0..n).rev() {
        for j in (0..m).rev() {
            let (mut score, mut mv) = (best[i + 1][j], b's');
            if best[i][j + 1] > score {
                score = best[i][j + 1];
                mv = b'o';
            }
            let single = similarity(&synced[i], &pairs[j].0);
            if single >= MIN_SIMILARITY && best[i + 1][j + 1] + single > score {
                score = best[i + 1][j + 1] + single;
                mv = b'1';
            }
            if j + 1 < m {
                // One of our lines may be two lines on Genius.
                let double = similarity(&synced[i], &format!("{} {}", pairs[j].0, pairs[j + 1].0));
                if double >= MIN_SIMILARITY && double > single && best[i + 1][j + 2] + double > score {
                    score = best[i + 1][j + 2] + double;
                    mv = b'2';
                }
            }
            best[i][j] = score;
            step[i][j] = mv;
        }
    }
    let mut out = vec![None; n];
    let (mut i, mut j) = (0, 0);
    while i < n && j < m {
        match step[i][j] {
            b's' => i += 1,
            b'o' => j += 1,
            b'1' => {
                out[i] = Some(pairs[j].1.clone());
                i += 1;
                j += 1;
            }
            _ => {
                out[i] = Some(join_translation(&pairs[j].1, &pairs[j + 1].1));
                i += 1;
                j += 2;
            }
        }
    }
    out
}

/// Dice coefficient over letter/digit bigrams: 1 for the same words, 0 for nothing shared.
fn similarity(a: &str, b: &str) -> f64 {
    let (left, right) = (bigrams(a), bigrams(b));
    if left.is_empty() || right.is_empty() {
        return 0.0;
    }
    let mut counts: HashMap<&str, usize> = HashMap::new();
    for gram in &left {
        *counts.entry(gram.as_str()).or_default() += 1;
    }
    let mut shared = 0usize;
    for gram in &right {
        if let Some(count) = counts.get_mut(gram.as_str()) {
            if *count > 0 {
                shared += 1;
                *count -= 1;
            }
        }
    }
    2.0 * shared as f64 / (left.len() + right.len()) as f64
}

/// Original/translated line pairs, section by section; a section whose line counts differ is skipped.
fn pairs(original: &[String], translated: &[String]) -> Vec<(String, String)> {
    let (left, right) = (sections(original), sections(translated));
    if left.len() == right.len() {
        return left
            .iter()
            .zip(&right)
            .filter(|(a, b)| a.len() == b.len())
            .flat_map(|(a, b)| a.iter().cloned().zip(b.iter().cloned()))
            .collect();
    }
    let flat_left: Vec<String> = left.into_iter().flatten().collect();
    let flat_right: Vec<String> = right.into_iter().flatten().collect();
    if flat_left.len() == flat_right.len() {
        flat_left.into_iter().zip(flat_right).collect()
    } else {
        Vec::new()
    }
}

fn sections(lines: &[String]) -> Vec<Vec<String>> {
    let mut out: Vec<Vec<String>> = vec![Vec::new()];
    for line in lines {
        if line.starts_with('[') && line.ends_with(']') {
            out.push(Vec::new());
        } else if let Some(last) = out.last_mut() {
            last.push(line.clone());
        }
    }
    out.into_iter().filter(|section| !section.is_empty()).collect()
}

fn join_translation(a: &str, b: &str) -> String {
    if b.is_empty() {
        return a.to_string();
    }
    if a.chars().last().is_some_and(|c| ".!?,;:…".contains(c)) {
        return format!("{a} {b}");
    }
    let first = b.split(' ').next().unwrap_or("");
    let keep = first == "I" || first.starts_with("I'") || b.chars().nth(1).is_some_and(char::is_uppercase);
    if keep {
        return format!("{a}, {b}");
    }
    let mut chars = b.chars();
    let head: String = chars.next().map(|c| c.to_lowercase().collect()).unwrap_or_default();
    format!("{a}, {head}{}", chars.as_str())
}

fn clean_title(title: &str) -> String {
    let mut out = String::new();
    let mut closing: Option<char> = None;
    for c in title.chars() {
        match closing {
            Some(end) if c == end => closing = None,
            Some(_) => {}
            None if c == '(' => closing = Some(')'),
            None if c == '[' => closing = Some(']'),
            None => out.push(c),
        }
    }
    match out.find(" - ") {
        Some(index) => out[..index].to_string(),
        None => out,
    }
}

fn normalize(text: &str) -> String {
    text.to_lowercase().chars().filter(|c| c.is_alphanumeric()).collect()
}

fn bigrams(text: &str) -> Vec<String> {
    let chars: Vec<char> = normalize(text).chars().collect();
    match chars.len() {
        0 => Vec::new(),
        1 => vec![chars[0].to_string()],
        len => (0..len - 1).map(|i| chars[i..i + 2].iter().collect()).collect(),
    }
}

fn unescape(text: &str) -> String {
    if !text.contains('&') {
        return text.to_string();
    }
    let mut out = String::with_capacity(text.len());
    let mut rest = text;
    while let Some(start) = rest.find('&') {
        out.push_str(&rest[..start]);
        rest = &rest[start..];
        let decoded = rest[1..].find(';').filter(|end| (1..=9).contains(end)).and_then(|end| {
            let entity = &rest[1..1 + end];
            let value = if let Some(hex) = entity.strip_prefix("#x").or_else(|| entity.strip_prefix("#X")) {
                u32::from_str_radix(hex, 16).ok().and_then(char::from_u32).map(String::from)
            } else if let Some(decimal) = entity.strip_prefix('#') {
                decimal.parse::<u32>().ok().and_then(char::from_u32).map(String::from)
            } else {
                match entity {
                    "amp" => Some("&".into()),
                    "lt" => Some("<".into()),
                    "gt" => Some(">".into()),
                    "quot" => Some("\"".into()),
                    "apos" => Some("'".into()),
                    "nbsp" => Some("\u{A0}".into()),
                    _ => None,
                }
            };
            value.map(|value| (value, end + 2))
        });
        match decoded {
            Some((value, consumed)) => {
                out.push_str(&value);
                rest = &rest[consumed..];
            }
            None => {
                out.push('&');
                rest = &rest[1..];
            }
        }
    }
    out.push_str(rest);
    out
}

fn same_language(a: &str, b: &str) -> bool {
    let base = |code: &str| code.split('-').next().unwrap_or("").to_ascii_lowercase();
    base(a) == base(b)
}

fn client() -> &'static reqwest::Client {
    static CLIENT: OnceLock<reqwest::Client> = OnceLock::new();
    CLIENT.get_or_init(|| {
        reqwest::Client::builder()
            .timeout(Duration::from_secs(8))
            .user_agent(USER_AGENT)
            .build()
            .unwrap_or_else(|_| reqwest::Client::new())
    })
}

fn cache() -> &'static Mutex<HashMap<String, Option<GeniusTranslation>>> {
    static CACHE: OnceLock<Mutex<HashMap<String, Option<GeniusTranslation>>>> = OnceLock::new();
    CACHE.get_or_init(|| Mutex::new(HashMap::new()))
}

async fn fetch_text(url: &str) -> Option<String> {
    if !url.starts_with(&format!("{GENIUS}/")) {
        return None;
    }
    let response = client().get(url).send().await.ok()?;
    if !response.status().is_success() {
        return None;
    }
    response.text().await.ok()
}

async fn fetch_json(url: &str) -> Option<serde_json::Value> {
    serde_json::from_str(&fetch_text(url).await?).ok()
}

async fn lookup(title: &str, artist: &str, lines: &[String], target: &str, fallback: &str) -> Option<GeniusTranslation> {
    let mut search = reqwest::Url::parse(&format!("{GENIUS}/api/search/song")).ok()?;
    search
        .query_pairs_mut()
        .append_pair("q", format!("{} {artist}", clean_title(title)).trim());
    let found = fetch_json(search.as_str()).await?;
    let hits: Vec<Hit> = found["response"]["sections"][0]["hits"]
        .as_array()?
        .iter()
        .map(|hit| &hit["result"])
        .map(|result| Hit {
            id: result["id"].as_u64().unwrap_or(0),
            title: result["title"].as_str().unwrap_or("").to_string(),
            artist: result["primary_artist"]["name"].as_str().unwrap_or("").to_string(),
        })
        .collect();
    let id = pick_song(&hits, title, artist)?;
    let info = fetch_json(&format!("{GENIUS}/api/songs/{id}")).await?;
    let song = &info["response"]["song"];
    let song_language = song["language"].as_str().filter(|code| !code.is_empty());
    let language = match song_language {
        Some(code) if same_language(code, target) => fallback,
        _ => target,
    };
    if song_language.is_some_and(|code| same_language(code, language)) {
        return None;
    }
    let translation_url = song["translation_songs"]
        .as_array()?
        .iter()
        .find(|entry| entry["language"].as_str().is_some_and(|code| same_language(code, language)))?["url"]
        .as_str()?
        .to_string();
    let original = lyric_lines(&fetch_text(song["url"].as_str()?).await?);
    let translated = lyric_lines(&fetch_text(&translation_url).await?);
    let aligned: Vec<Option<String>> = align(lines, &original, &translated)
        .into_iter()
        .zip(lines)
        .map(|(line, source)| line.filter(|text| normalize(text) != normalize(source)))
        .collect();
    aligned.iter().any(Option::is_some).then(|| GeniusTranslation {
        lines: aligned,
        language: language.to_string(),
    })
}

/// Genius's community translation of a song, lined up with `lines`: `None` when Genius doesn't
/// know the song, has no translation in the language wanted, or none of its lines match ours.
#[tauri::command]
pub async fn genius_translation(
    title: String,
    artist: String,
    lines: Vec<String>,
    target: String,
    fallback: String,
) -> Option<GeniusTranslation> {
    let key = format!("{target}|{fallback}|{artist}|{title}|{}", lines.join("\n"));
    if let Some(hit) = cache().lock().ok().and_then(|cache| cache.get(&key).cloned()) {
        return hit;
    }
    let result = lookup(&title, &artist, &lines, &target, &fallback).await;
    if let Ok(mut cache) = cache().lock() {
        if cache.len() >= CACHE_SIZE {
            cache.clear();
        }
        cache.insert(key, result.clone());
    }
    result
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::Value;

    const GOLDEN: &str = include_str!("../../modules/karaoke-view/genius-translation-golden.json");

    fn golden() -> Value {
        serde_json::from_str(GOLDEN).expect("golden parses")
    }

    fn strings(value: &Value) -> Vec<String> {
        value.as_array().unwrap().iter().map(|v| v.as_str().unwrap().to_string()).collect()
    }

    #[test]
    fn reads_lyric_lines_out_of_the_page() {
        let golden = golden();
        assert_eq!(lyric_lines(golden["html"].as_str().unwrap()), strings(&golden["lines"]));
    }

    #[test]
    fn similarity_matches_golden() {
        for case in golden()["similarity"].as_array().unwrap() {
            let got = similarity(case["a"].as_str().unwrap(), case["b"].as_str().unwrap());
            assert!((got - case["expected"].as_f64().unwrap()).abs() < 1e-12, "{case}: {got}");
        }
    }

    #[test]
    fn aligns_translations_like_golden() {
        for case in golden()["align"].as_array().unwrap() {
            let expected: Vec<Option<String>> = case["expected"]
                .as_array()
                .unwrap()
                .iter()
                .map(|v| v.as_str().map(str::to_string))
                .collect();
            let got = align(&strings(&case["synced"]), &strings(&case["original"]), &strings(&case["translated"]));
            assert_eq!(got, expected, "{}", case["name"]);
        }
    }

    #[test]
    fn picks_the_song_like_golden() {
        for case in golden()["pick"].as_array().unwrap() {
            let hits: Vec<Hit> = case["hits"]
                .as_array()
                .unwrap()
                .iter()
                .map(|hit| Hit {
                    id: hit["id"].as_u64().unwrap(),
                    title: hit["title"].as_str().unwrap().to_string(),
                    artist: hit["artist"].as_str().unwrap().to_string(),
                })
                .collect();
            let got = pick_song(&hits, case["title"].as_str().unwrap(), case["artist"].as_str().unwrap());
            assert_eq!(got, case["expected"].as_u64(), "{case}");
        }
    }
}
