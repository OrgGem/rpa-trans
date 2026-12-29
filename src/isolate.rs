//! Three independent, explicitly enrolled VoxLock streams on dedicated workers.
//! Each hears the same mix. A missing reference must never trigger VoxLock's
//! default behavior of forwarding the mix while it learns the first speaker.

use sherpa_onnx::LinearResampler;
use sherpa_onnx_sys as sys;
use std::{
    collections::VecDeque,
    ffi::CString,
    path::Path,
    ptr, slice,
    sync::{
        mpsc::{sync_channel, Receiver, SyncSender},
        Arc,
    },
    thread::{self, JoinHandle},
};

const DEVICE_HZ: i32 = 24_000;
const MODEL_HZ: i32 = 16_000;
const PACKET: usize = 9_600; // 200 ms of mono PCM16LE
const REFERENCE: usize = 4 * DEVICE_HZ as usize * 2;
const MODEL_ERROR: &str = "Không thể nạp mô hình tách giọng.";
const SAMPLE_ERROR: &str = "Hãy thu riêng 4 giây nói rõ của từng người.";
const AUDIO_ERROR: &str = "Không thể tách âm thanh đồng bộ. Đã dừng phiên dịch.";

// Present in the 2.0.4 public C API but absent from its Rust bindings.
extern "C" {
    fn SherpaOnnxOnlineSpeechDenoiserSetVoiceSample(
        sd: *const sys::OnlineSpeechDenoiser,
        samples: *const f32,
        n: i32,
        sample_rate: i32,
    ) -> i32;
}

struct Voice(*const sys::OnlineSpeechDenoiser);

impl Drop for Voice {
    fn drop(&mut self) {
        // SAFETY: created once below, never shared or cloned.
        unsafe { sys::SherpaOnnxDestroyOnlineSpeechDenoiser(self.0) }
    }
}

struct Output(*const sys::DenoisedAudio);

impl Drop for Output {
    fn drop(&mut self) {
        // SAFETY: one owned, non-null result of the matching Run call.
        unsafe { sys::SherpaOnnxDestroyDenoisedAudio(self.0) }
    }
}

fn decode(pcm: &[u8]) -> Vec<f32> {
    pcm.as_chunks::<2>()
        .0
        .iter()
        .map(|&p| i16::from_le_bytes(p) as f32 / 32768.0)
        .collect()
}

fn reference(pcm: &[u8], down: &LinearResampler) -> Result<Vec<f32>, &'static str> {
    if pcm.len() != REFERENCE {
        return Err(SAMPLE_ERROR);
    }
    let audio = decode(pcm);
    // Reject silence, a DC offset or a brief click. This energy check cannot
    // verify that the speaker is alone, or that different people enrolled.
    let active = audio
        .as_chunks::<480>()
        .0
        .iter()
        .filter(|frame| {
            let mean = frame.iter().sum::<f32>() / 480.0;
            frame.iter().map(|x| (x - mean).powi(2)).sum::<f32>() > 480.0 * 0.002_f32.powi(2)
        })
        .count();
    if active < 50 {
        return Err(SAMPLE_ERROR);
    }
    // Select the loudest 3 continuous seconds, to within a 20 ms frame.
    // Exactly 3 s also avoids the native API logging a length diagnostic.
    let audio = down.resample(&audio, true);
    if audio.len() != 4 * MODEL_HZ as usize {
        return Err(SAMPLE_ERROR);
    }
    let energy: Vec<f32> = audio
        .as_chunks::<320>()
        .0
        .iter()
        .map(|frame| frame.iter().map(|x| x * x).sum())
        .collect();
    let (_, start) = energy
        .windows(150)
        .enumerate()
        .map(|(i, window)| (window.iter().sum::<f32>(), i * 320))
        .max_by(|a, b| a.0.total_cmp(&b.0))
        .ok_or(SAMPLE_ERROR)?;
    Ok(audio[start..start + 3 * MODEL_HZ as usize].to_vec())
}

fn model_path(dir: &str, name: &str) -> Result<CString, &'static str> {
    let path = Path::new(dir).join(name);
    if !path.is_file() {
        return Err(MODEL_ERROR);
    }
    CString::new(path.to_str().ok_or(MODEL_ERROR)?).map_err(|_| MODEL_ERROR)
}

struct Channel {
    voice: Voice,
    up: LinearResampler,
}

impl Channel {
    fn enroll(dir: &str, sample: &[f32]) -> Result<Self, &'static str> {
        let enroll = model_path(dir, "enroll.onnx")?;
        let chunk = model_path(dir, "chunk_int8.onnx")?;
        let config = sys::OnlineSpeechDenoiserConfig {
            model: sys::OfflineSpeechDenoiserModelConfig {
                gtcrn: sys::OfflineSpeechDenoiserGtcrnModelConfig { model: ptr::null() },
                dpdfnet: sys::OfflineSpeechDenoiserDpdfNetModelConfig {
                    model: ptr::null(),
                    attenuation_limit_db: 0.0,
                },
                num_threads: 1,
                debug: 0,
                provider: c"cpu".as_ptr(),
                voxlock: sys::OfflineSpeechDenoiserVoxLockModelConfig {
                    enroll_model: enroll.as_ptr(),
                    chunk_model: chunk.as_ptr(),
                    voice_sample: ptr::null(),
                },
            },
        };
        // SAFETY: native code copies the config strings and PCM during these
        // synchronous calls. Take ownership immediately to cover early returns.
        let raw = unsafe { sys::SherpaOnnxCreateOnlineSpeechDenoiser(&config) };
        if raw.is_null() {
            return Err(MODEL_ERROR);
        }
        let voice = Voice(raw);
        unsafe {
            if sys::SherpaOnnxOnlineSpeechDenoiserGetSampleRate(raw) != MODEL_HZ {
                return Err(MODEL_ERROR);
            }
            if SherpaOnnxOnlineSpeechDenoiserSetVoiceSample(
                raw,
                sample.as_ptr(),
                sample.len() as i32,
                MODEL_HZ,
            ) != 0
            {
                return Err(SAMPLE_ERROR);
            }
        }
        Ok(Self {
            voice,
            up: LinearResampler::create(MODEL_HZ, DEVICE_HZ).ok_or(MODEL_ERROR)?,
        })
    }

    fn feed(&mut self, input: &[f32]) -> Result<Vec<u8>, &'static str> {
        // SAFETY: this channel's handle is exclusively owned, input is one
        // bounded, normalized packet, and Run consumes it synchronously.
        let raw = unsafe {
            sys::SherpaOnnxOnlineSpeechDenoiserRun(
                self.voice.0,
                input.as_ptr(),
                input.len() as i32,
                MODEL_HZ,
            )
        };
        if raw.is_null() {
            return Ok(Vec::new()); // Model lookahead.
        }
        let output = Output(raw);
        // SAFETY: the guard keeps this result alive until all samples are copied.
        let audio = unsafe { &*output.0 };
        if audio.sample_rate != MODEL_HZ
            || audio.samples.is_null()
            || !(1..=MODEL_HZ).contains(&audio.n)
        {
            return Err(AUDIO_ERROR);
        }
        // SAFETY: Sherpa's returned allocation contains n consecutive floats.
        let samples = unsafe { slice::from_raw_parts(audio.samples, audio.n as usize) };
        let converted = self.up.resample(samples, false);
        if converted.is_empty() {
            return Err(AUDIO_ERROR);
        }
        let mut result = Vec::with_capacity(2 * converted.len());
        for value in converted {
            if !value.is_finite() {
                return Err(AUDIO_ERROR);
            }
            // Saturating conversion avoids wraparound on model overshoot.
            result.extend(((value * 32768.0).round() as i16).to_le_bytes());
        }
        Ok(result)
    }
}

// A single worker owns its model from creation to destruction. No native
// handles cross a thread boundary. Only one packet can be in flight.
struct Worker {
    input: Option<SyncSender<Arc<Vec<f32>>>>,
    output: Receiver<Result<Vec<u8>, &'static str>>,
    handle: Option<JoinHandle<()>>,
    pending: VecDeque<u8>,
}

impl Worker {
    fn launch(dir: &str, sample: Vec<f32>) -> Result<Self, &'static str> {
        let dir = dir.to_owned();
        let (input, rx) = sync_channel::<Arc<Vec<f32>>>(1);
        let (tx, output) = sync_channel(1);
        let handle = thread::Builder::new()
            .spawn(move || {
                let result = Channel::enroll(&dir, &sample);
                drop(sample);
                let mut channel = match result {
                    Ok(channel) => channel,
                    Err(message) => {
                        let _ = tx.send(Err(message));
                        return;
                    }
                };
                // First message acknowledges enrollment, before microphone use.
                if tx.send(Ok(Vec::new())).is_err() {
                    return;
                }
                while let Ok(frame) = rx.recv() {
                    let audio = channel.feed(&frame);
                    let failed = audio.is_err();
                    if tx.send(audio).is_err() || failed {
                        break;
                    }
                }
            })
            .map_err(|_| MODEL_ERROR)?;
        Ok(Self {
            input: Some(input),
            output,
            handle: Some(handle),
            pending: VecDeque::new(),
        })
    }

    fn receive(&mut self) -> Result<(), &'static str> {
        self.pending
            .extend(self.output.recv().map_err(|_| AUDIO_ERROR)??);
        Ok(())
    }
}

impl Drop for Worker {
    fn drop(&mut self) {
        self.input.take();
        if let Some(handle) = self.handle.take() {
            let _ = handle.join();
        }
    }
}

/// VoxLock can extract nearly identical speech for two similar references,
/// especially when one person is silent. Suppress only highly correlated
/// copies and send silence in their place to preserve each session clock.
/// Prefer the recent winner within 3 dB to avoid switching lanes every 200 ms.
#[derive(Default)]
struct DuplicateGuard {
    kept: [bool; 3],
}

impl DuplicateGuard {
    fn apply(&mut self, group: &mut [Vec<u8>; 3]) {
        let samples = group.each_ref().map(|packet| decode(packet));
        let energy = samples
            .each_ref()
            .map(|s| s.iter().map(|v| v * v).sum::<f32>());
        let priority = |i: usize| energy[i] * if self.kept[i] { 2.0 } else { 1.0 };
        let mut order = [0, 1, 2];
        order.sort_by(|&i, &j| priority(j).total_cmp(&priority(i)));
        self.kept = [false; 3];
        for i in order {
            if energy[i] == 0.0 {
                continue;
            }
            let duplicate = (0..3).any(|j| {
                if !self.kept[j] {
                    return false;
                }
                let dot: f32 = samples[i].iter().zip(&samples[j]).map(|(x, y)| x * y).sum();
                dot.abs() > 0.94 * (energy[i] * energy[j]).sqrt()
            });
            if duplicate {
                group[i].fill(0);
            } else {
                self.kept[i] = true;
            }
        }
    }
}

pub struct Isolator {
    down: LinearResampler,
    channels: [Worker; 3],
    lag: usize,
    duplicates: DuplicateGuard,
}

impl Isolator {
    pub fn new(dir: &str, samples: Vec<Vec<u8>>) -> Result<Self, &'static str> {
        let [a, b, c]: [Vec<u8>; 3] = samples.try_into().map_err(|_| SAMPLE_ERROR)?;
        if a == b || b == c || a == c {
            return Err(SAMPLE_ERROR);
        }
        let down = LinearResampler::create(DEVICE_HZ, MODEL_HZ).ok_or(MODEL_ERROR)?;
        let refs = [
            reference(&a, &down)?,
            reference(&b, &down)?,
            reference(&c, &down)?,
        ];
        let [first, second, third] = refs;
        let mut channels = [
            Worker::launch(dir, first)?,
            Worker::launch(dir, second)?,
            Worker::launch(dir, third)?,
        ];
        for channel in &mut channels {
            channel.receive()?;
        }
        Ok(Self {
            down,
            channels,
            lag: 0,
            duplicates: DuplicateGuard::default(),
        })
    }

    /// Preserve the model and filter history across packets, even in silence.
    /// Treat any error as terminal: never substitute the raw microphone signal.
    pub fn push(&mut self, frame: Vec<u8>) -> Result<Vec<[Vec<u8>; 3]>, &'static str> {
        if frame.len() != PACKET {
            return Err(AUDIO_ERROR);
        }
        let mix = self.down.resample(&decode(&frame), false);
        if mix.is_empty() {
            return Err(AUDIO_ERROR);
        }
        let mix = Arc::new(mix);
        for channel in &self.channels {
            channel
                .input
                .as_ref()
                .ok_or(AUDIO_ERROR)?
                .send(Arc::clone(&mix))
                .map_err(|_| AUDIO_ERROR)?;
        }
        for channel in &mut self.channels {
            channel.receive()?;
        }
        self.lag += 1;
        let mut packets = Vec::new();
        while self.channels.iter().all(|ch| ch.pending.len() >= PACKET) {
            self.lag = self.lag.checked_sub(1).ok_or(AUDIO_ERROR)?;
            let mut group = self
                .channels
                .each_mut()
                .map(|ch| ch.pending.drain(..PACKET).collect());
            self.duplicates.apply(&mut group);
            packets.push(group);
        }
        if self.lag > 10
            || self
                .channels
                .iter()
                .any(|ch| ch.pending.len() > 10 * PACKET)
        {
            return Err(AUDIO_ERROR);
        }
        Ok(packets)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn suppresses_correlated_copies_without_shifting_other_lanes() {
        let tone = |amp: i16, period: usize| -> Vec<u8> {
            (0..PACKET / 2)
                .flat_map(|i| {
                    if i % period == 0 {
                        amp.to_le_bytes()
                    } else {
                        (-amp).to_le_bytes()
                    }
                })
                .collect()
        };
        let mut guard = DuplicateGuard::default();
        let mut group = [tone(4000, 2), tone(2000, 3), tone(3000, 2)];
        guard.apply(&mut group);
        assert_eq!(group, [tone(4000, 2), tone(2000, 3), vec![0; PACKET]]);
        // A slight amplitude variation shouldn't transfer the voice.
        group[2] = tone(4100, 2);
        guard.apply(&mut group);
        assert_eq!(group[2], vec![0; PACKET]);
    }

    #[test]
    #[ignore = "Requires VOX_DIR with the VoxLock int8 release models and test_wavs"]
    fn voxlock_mixed_audio() {
        let dir = std::env::var("VOX_DIR").unwrap();
        let read = |name: &str| -> Vec<u8> {
            let wave = sherpa_onnx::Wave::read(&format!("{dir}/test_wavs/{name}.wav")).unwrap();
            LinearResampler::create(wave.sample_rate(), DEVICE_HZ)
                .unwrap()
                .resample(wave.samples(), true)
                .into_iter()
                .flat_map(|x| ((x * 32768.0).round() as i16).to_le_bytes())
                .collect()
        };
        let refs = [
            "zh-voice-sample-f",
            "zh-voice-sample-m",
            "en-voice-sample-f",
        ]
        .map(|name| {
            let mut pcm = read(name);
            pcm.resize(REFERENCE, 0);
            pcm
        });
        assert!(Isolator::new(&dir, vec![refs[0].clone(); 3]).is_err());
        let mut invalid = refs.to_vec();
        invalid[1].fill(0);
        assert!(Isolator::new(&dir, invalid).is_err());

        // The fixture contains two Chinese speakers. Add a third, English
        // speaker after 4 seconds to exercise a three-source mixture.
        let mut mix = decode(&read("zh-combined"));
        let third = decode(&refs[2]);
        for (x, y) in mix[DEVICE_HZ as usize * 4..].iter_mut().zip(&third) {
            *x = (*x + y) * 0.5;
        }
        let mut iso = Isolator::new(&dir, Vec::from(refs)).unwrap();
        let mut tracks: [Vec<f32>; 3] = Default::default();
        for chunk in mix.as_chunks::<{ PACKET / 2 }>().0.iter().take(40) {
            let input = chunk
                .iter()
                .flat_map(|x| ((x * 32768.0).round() as i16).to_le_bytes())
                .collect();
            for group in iso.push(input).unwrap() {
                for (i, samples) in group.iter().enumerate() {
                    assert_eq!(samples.len(), PACKET);
                    tracks[i].extend(decode(samples));
                }
            }
        }

        // Check relative suppression and alignment on this fixture only.
        // This does not estimate real-world speaker accuracy.
        let offset = 4 * DEVICE_HZ as usize;
        let power = |samples: &[f32]| samples.iter().map(|x| x * x).sum::<f32>();
        let mut correlation = [0.0; 3];
        for (i, track) in tracks.iter().enumerate() {
            let received = track.len() * 2 / PACKET;
            assert!((38..=40).contains(&received), "packets {received}");
            let y = &track[offset..];
            let x = &third[..y.len()];
            let dot: f32 = x.iter().zip(y).map(|(a, b)| a * b).sum();
            correlation[i] = dot / (power(x) * power(y)).sqrt();
        }
        let before = tracks.each_ref().map(|track| power(&track[..offset]));
        assert!(
            before[2] < before[0].min(before[1]) * 0.1,
            "leakage {before:?}"
        );
        assert!(
            correlation[2] > 0.2 && correlation[2] > correlation[0].max(correlation[1]),
            "third source correlations {correlation:?}"
        );
    }
}
