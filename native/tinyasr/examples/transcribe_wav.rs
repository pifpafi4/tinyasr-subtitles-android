// Host-side sanity check for the vendored tinyasr engine and the bundled model.
// Feeds a 16 kHz mono 16-bit PCM WAV file into a live Session (greedy, low_cpu)
// exactly like the Android app does and prints the emitted events.
//
// Usage: cargo run --release --example transcribe_wav -- <file.wav> <model-dir>

use std::env;
use std::fs;
use std::path::Path;
use std::process::ExitCode;
use tinyasr::{Event, Models, Options, Session};

fn read_wav_16k_mono_s16(path: &Path) -> Result<Vec<f32>, String> {
    let bytes = fs::read(path).map_err(|e| format!("read {}: {e}", path.display()))?;
    if bytes.len() < 12 || &bytes[0..4] != b"RIFF" || &bytes[8..12] != b"WAVE" {
        return Err("not a RIFF/WAVE file".into());
    }
    let mut fmt_ok = false;
    let mut data: Option<&[u8]> = None;
    let mut pos = 12usize;
    while pos + 8 <= bytes.len() {
        let id = &bytes[pos..pos + 4];
        let size = u32::from_le_bytes(bytes[pos + 4..pos + 8].try_into().unwrap()) as usize;
        let body = pos + 8;
        let end = body.saturating_add(size).min(bytes.len());
        if id == b"fmt " && size >= 16 {
            let format = u16::from_le_bytes(bytes[body..body + 2].try_into().unwrap());
            let channels = u16::from_le_bytes(bytes[body + 2..body + 4].try_into().unwrap());
            let rate = u32::from_le_bytes(bytes[body + 4..body + 8].try_into().unwrap());
            let bits = u16::from_le_bytes(bytes[body + 14..body + 16].try_into().unwrap());
            if format != 1 || channels != 1 || rate != 16_000 || bits != 16 {
                return Err(format!(
                    "expected 16 kHz mono PCM16, got format={format} channels={channels} rate={rate} bits={bits}"
                ));
            }
            fmt_ok = true;
        } else if id == b"data" {
            data = Some(&bytes[body..end]);
        }
        pos = body + size + (size & 1);
    }
    if !fmt_ok {
        return Err("missing fmt chunk".into());
    }
    let data = data.ok_or("missing data chunk")?;
    let mut out = Vec::with_capacity(data.len() / 2);
    for pair in data.chunks_exact(2) {
        let s = i16::from_le_bytes([pair[0], pair[1]]);
        out.push(s as f32 / 32768.0);
    }
    Ok(out)
}

fn words_text(words: &[tinyasr::Word]) -> String {
    let mut out = String::new();
    let mut prev = false;
    for w in words {
        if w.text == "\n" || w.text == "\n\n" {
            if !out.is_empty() && !out.ends_with(' ') {
                out.push(' ');
            }
            prev = false;
            continue;
        }
        if !out.is_empty() && prev && !w.join {
            out.push(' ');
        }
        out.push_str(&w.text);
        prev = true;
    }
    out
}

fn main() -> ExitCode {
    let args: Vec<String> = env::args().collect();
    if args.len() < 3 {
        eprintln!("usage: transcribe_wav <file.wav> <model-dir>");
        return ExitCode::from(2);
    }
    let wav = Path::new(&args[1]);
    let dir = Path::new(&args[2]);
    let pcm = match read_wav_16k_mono_s16(wav) {
        Ok(p) => p,
        Err(e) => {
            eprintln!("wav error: {e}");
            return ExitCode::from(1);
        }
    };
    println!("audio: {} samples = {:.2} s", pcm.len(), pcm.len() as f32 / 16_000.0);

    let mut models = match Models::load_file(dir.join("en-ru-uk.tzf"), dir.join("silero_vad.onnx")) {
        Ok(m) => m,
        Err(e) => {
            eprintln!("model load error: {e}");
            return ExitCode::from(1);
        }
    };
    println!("tinyasr version: {}, langs: {:?}, chunk_ms: {}", tinyasr::version(), models.langs(), models.chunk_ms());
    if let Err(e) = models.set_para_file(Some(&dir.join("tinypar.tpar"))) {
        eprintln!("tinypar warning: {e}");
    }
    let threads = std::thread::available_parallelism().map(|n| n.get()).unwrap_or(1).min(4);
    models.set_threads(threads);

    let opts = Options { beam: 1, low_cpu: true, ..Options::default() };
    let mut session: Session = match Session::new(&models, "ru", opts) {
        Ok(s) => s,
        Err(e) => {
            eprintln!("session error: {e}");
            return ExitCode::from(1);
        }
    };

    let chunk = (models.chunk_ms() as usize) * 16;
    println!("chunk: {chunk} samples");
    let mut committed: Vec<tinyasr::Word> = Vec::new();
    let mut partials = 0usize;
    let mut last_printed = String::new();
    for (idx, part) in pcm.chunks(chunk).enumerate() {
        let t = (idx * chunk) as f32 / 16_000.0;
        for ev in session.push(part) {
            match ev {
                Event::Commit(words) => {
                    let text = words_text(&words);
                    println!("[{t:5.2}s] COMMIT: {text}");
                    committed.extend(words);
                }
                Event::Replace(words) => {
                    println!("[{t:5.2}s] REPLACE: {}", words_text(&words));
                    committed = words;
                }
                Event::Partial { open, tail } => {
                    partials += 1;
                    let mut all = open;
                    all.extend(tail);
                    let text = words_text(&all);
                    if text != last_printed {
                        println!("[{t:5.2}s] PARTIAL: {text}");
                        last_printed = text;
                    }
                }
                Event::Eou { at, p } => {
                    println!("[{t:5.2}s] EOU at={at:.2} p={p:.2}");
                }
            }
        }
    }
    for ev in session.finish() {
        match ev {
            Event::Commit(words) => {
                println!("[finish] COMMIT: {}", words_text(&words));
                committed.extend(words);
            }
            Event::Replace(words) => {
                println!("[finish] REPLACE: {}", words_text(&words));
                committed = words;
            }
            Event::Partial { open, tail } => {
                let mut all = open;
                all.extend(tail);
                println!("[finish] PARTIAL: {}", words_text(&all));
            }
            Event::Eou { at, p } => println!("[finish] EOU at={at:.2} p={p:.2}"),
        }
    }
    println!("\nFINAL: {}", words_text(&committed));
    println!("partial events: {partials}");
    ExitCode::SUCCESS
}
