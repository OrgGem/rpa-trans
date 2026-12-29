//! Turn-based speaker routing for one microphone. Keep the original 24 kHz
//! packets intact. Only the local speaker model sees a resampled copy.

const FRAME_BYTES: usize = 9_600; // 200 ms, mono 24 kHz signed PCM16 LE
const SLICE_BYTES: usize = FRAME_BYTES / 10; // 20 ms
const MAX_FRAMES: usize = 9;
const MAX_SPEAKERS: usize = 3;

type Routed = Vec<(usize, Vec<u8>)>;
type Extract = Box<dyn Fn(&[f32]) -> Result<Option<Vec<f32>>, &'static str> + Send>;

pub struct Router {
    extract: Extract,
    profiles: Profiles,
    frames: Vec<Vec<u8>>,
    levels: Vec<f32>,
    noise: f32,
    after_pause: bool,
}

impl Router {
    #[cfg(any(target_os = "android", feature = "host-models"))]
    pub fn new(model_path: &str) -> Result<Self, &'static str> {
        use sherpa_onnx::{
            LinearResampler, SpeakerEmbeddingExtractor, SpeakerEmbeddingExtractorConfig,
        };

        const MODEL_ERROR: &str = "Không thể tải mô hình nhận diện người nói.";
        const RATE_ERROR: &str = "Không thể chuyển tần số lấy mẫu âm thanh.";
        if !std::path::Path::new(model_path).is_file() {
            return Err(MODEL_ERROR);
        }
        let model = SpeakerEmbeddingExtractor::create(&SpeakerEmbeddingExtractorConfig {
            model: Some(model_path.to_owned()),
            ..Default::default()
        })
        .ok_or(MODEL_ERROR)?;
        let converter = LinearResampler::create(24_000, 16_000).ok_or(RATE_ERROR)?;
        Ok(Self::with_extractor(Box::new(move |pcm| {
            let stream = model
                .create_stream()
                .ok_or("Không thể bắt đầu nhận diện người nói.")?;
            let samples = converter.resample(pcm, true);
            if samples.len() != pcm.len() * 2 / 3 {
                return Err(RATE_ERROR);
            }
            stream.accept_waveform(16_000, &samples);
            stream.input_finished();
            if !model.is_ready(&stream) {
                return Ok(None);
            }
            model
                .compute(&stream)
                .map(Some)
                .ok_or("Không thể phân tích giọng nói.")
        })))
    }

    #[cfg(not(any(target_os = "android", feature = "host-models")))]
    pub fn new(_: &str) -> Result<Self, &'static str> {
        Err("Bản dựng này chưa hỗ trợ nhận diện người nói.")
    }

    #[cfg(any(test, target_os = "android", feature = "host-models"))]
    fn with_extractor(extract: Extract) -> Self {
        Self {
            extract,
            profiles: Profiles::default(),
            frames: Vec::with_capacity(MAX_FRAMES),
            levels: Vec::with_capacity(MAX_FRAMES * 10),
            noise: 24.0,
            after_pause: true,
        }
    }

    /// A quiet packet ends a turn. Long turns are scored in bounded windows
    /// so that continuous speech never waits indefinitely for a pause.
    /// Discard the router on error. Do not replay unclassified packets.
    pub fn push(&mut self, frame: Vec<u8>) -> Result<Routed, &'static str> {
        if frame.len() != FRAME_BYTES {
            return Err("Cần gói âm thanh PCM16 một kênh, 24 kHz, dài 200 ms.");
        }
        let before = self.levels.len();
        for slice in frame.as_chunks::<SLICE_BYTES>().0 {
            if let Some(level) = speech_level(slice, &mut self.noise) {
                self.levels.push(level);
            }
        }
        let quiet = self.levels.len() - before < 2;
        self.frames.push(frame);
        if !quiet && self.frames.len() < MAX_FRAMES {
            return Ok(Vec::new());
        }

        // Short replies can match a speaker, but need more evidence to
        // establish or adapt a profile. Steady hum mustn't claim a slot.
        if self.levels.len() >= 20 {
            self.levels.sort_unstable_by(f32::total_cmp);
            let n = self.levels.len();
            let varied = self.levels[n * 9 / 10] > 1.5 * self.levels[n / 10];
            if varied {
                let end = self.frames.len() - usize::from(quiet);
                let pcm: Vec<_> = self.frames[..end].iter().flat_map(|f| decode(f)).collect();
                if let Some(vector) = (self.extract)(&pcm)? {
                    self.profiles.assign(vector, n >= 35, self.after_pause);
                }
            }
        }
        self.levels.clear();
        self.after_pause = quiet;
        let speaker = self.profiles.current;
        Ok(self.frames.drain(..).map(|f| (speaker, f)).collect())
    }
}

fn decode(bytes: &[u8]) -> impl Iterator<Item = f32> + '_ {
    bytes
        .as_chunks::<2>()
        .0
        .iter()
        .map(|&b| i16::from_le_bytes(b) as f32 / 32768.0)
}

/// Centered RMS in PCM units with a slowly rising room-noise estimate.
/// Detection affects segmentation and learning. Quiet packets are still emitted.
fn speech_level(slice: &[u8], noise: &mut f32) -> Option<f32> {
    let mut sum = 0.0;
    let mut squares = 0.0;
    let mut crossings = 0;
    let mut last = 0.0;
    for x in decode(slice) {
        sum += x;
        squares += x * x;
        crossings += usize::from((x < 0.0) != (last < 0.0));
        last = x;
    }
    let n = (SLICE_BYTES / 2) as f32;
    let rms = 32768.0 * (squares / n - (sum / n).powi(2)).max(0.0).sqrt();
    let active = rms > (*noise * 2.5).max(64.0) && crossings < 160;
    let rate = if rms < *noise {
        0.15
    } else if active {
        0.0002
    } else {
        0.04
    };
    *noise = (*noise + rate * (rms - *noise)).clamp(16.0, 400.0);
    active.then_some(rms)
}

#[derive(Default)]
struct Profiles {
    centers: Vec<Vec<f32>>,
    current: usize,
}

fn normalize(v: &mut [f32]) -> bool {
    let norm = v.iter().map(|x| x * x).sum::<f32>().sqrt();
    if !norm.is_finite() || norm <= 1e-8 {
        return false;
    }
    for x in v {
        *x /= norm;
    }
    true
}

impl Profiles {
    fn assign(&mut self, mut v: Vec<f32>, learn: bool, after_pause: bool) {
        if !normalize(&mut v) {
            return;
        }
        let mut best = 0;
        let mut score = -2.0;
        let mut second = -2.0;
        for (i, center) in self.centers.iter().enumerate() {
            let similarity = v.iter().zip(center).map(|(x, y)| x * y).sum::<f32>();
            if similarity > score {
                second = score;
                score = similarity;
                best = i;
            } else if similarity > second {
                second = similarity;
            }
        }
        // Requiring a stronger mismatch mid-sentence reduces duplicate slots.
        let new_below = if after_pause { 0.30 } else { 0.15 };
        if learn && self.centers.len() < MAX_SPEAKERS && score < new_below {
            self.current = self.centers.len();
            self.centers.push(v);
        } else if score >= 0.35 && score - second >= 0.08 {
            self.current = best;
            if learn && score >= 0.50 {
                let center = &mut self.centers[best];
                for (x, y) in center.iter_mut().zip(v) {
                    *x = 0.85 * *x + 0.15 * y;
                }
                normalize(center);
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// End-to-end local inference on the three VoxLock reference recordings.
    /// Run with `cargo test --features host-models recorded_turns -- --ignored`.
    #[cfg(feature = "host-models")]
    #[test]
    #[ignore = "requires SPEAKER_MODEL and the extracted VoxLock test WAVs"]
    fn recorded_turns() {
        use sherpa_onnx::{LinearResampler, Wave};
        use std::env;
        let model = env::var("SPEAKER_MODEL").expect("set SPEAKER_MODEL to the CAMP+ ONNX file");
        let dir = env::var("SPEAKER_TEST_WAV_DIR")
            .unwrap_or_else(|_| "target/deps/sherpa-onnx-voxlock-int8/test_wavs".into());
        let mut router = Router::new(&model).unwrap();
        let voices = [
            "en-voice-sample-f",
            "zh-voice-sample-f",
            "zh-voice-sample-m",
        ];
        for id in [0, 1, 2, 0, 2, 1] {
            let path = format!("{dir}/{}.wav", voices[id]);
            let wav = Wave::read(&path).unwrap_or_else(|| panic!("cannot read {path}"));
            let converter = LinearResampler::create(wav.sample_rate(), 24_000).unwrap();
            let mut pcm: Vec<_> = converter
                .resample(wav.samples(), true)
                .iter()
                .flat_map(|x| ((x * 32768.) as i16).to_le_bytes())
                .collect();
            // Pad the last partial packet and append one full packet of silence.
            pcm.resize((pcm.len().div_ceil(FRAME_BYTES) + 1) * FRAME_BYTES, 0);
            let mut returned = Vec::new();
            for frame in pcm.chunks(FRAME_BYTES) {
                for (assigned, bytes) in router.push(frame.to_vec()).unwrap() {
                    assert_eq!(id, assigned, "unexpected speaker for {path}");
                    assert_eq!(bytes.len(), FRAME_BYTES);
                    returned.extend(bytes);
                }
            }
            assert!(returned == pcm, "missing or altered audio for {path}");
        }
    }

    fn frame(amplitude: i16) -> Vec<u8> {
        (0..FRAME_BYTES / 2)
            .flat_map(|i| {
                let x = if i % 120 < 60 { amplitude } else { -amplitude };
                x.to_le_bytes()
            })
            .collect()
    }

    #[test]
    fn assigns_three_stable_slots_and_limits_unknowns() {
        let mut p = Profiles::default();
        for i in [0, 1, 2, 1, 0, 2] {
            let mut v = vec![0.01; 4];
            v[i] = 2.0;
            p.assign(v, true, true);
            assert_eq!(p.current, i);
        }
        p.assign(vec![0., 0., 0., 1.], true, true);
        assert_eq!(p.centers.len(), MAX_SPEAKERS);
        assert_eq!(p.current, 2);
        p.assign(vec![1., 0., 0., 0.], false, true);
        assert_eq!(p.current, 0);
    }

    #[test]
    fn uncertain_embeddings_do_not_change_the_last_reliable_match() {
        let mut p = Profiles::default();
        p.assign(vec![1., 0., 0.], true, true);
        p.assign(vec![0., 1., 0.], true, true);
        let stable = p.centers.clone();
        p.assign(vec![0., 0., 1.], false, true); // short reply
        p.assign(vec![0., 0.2, 1.], true, false); // mid-sentence
        p.assign(vec![1., 0.98, 0.], true, true); // near tie
        p.assign(vec![0.; 3], true, true);
        p.assign(vec![f32::NAN; 3], true, true);
        assert_eq!(p.current, 1);
        assert_eq!(p.centers, stable);
    }

    #[test]
    fn bounded_windows_preserve_packet_order_and_all_audio() {
        let mut r = Router::with_extractor(Box::new(|pcm| {
            assert_eq!(pcm.len(), MAX_FRAMES * 4800);
            Ok(Some(vec![1., 0.]))
        }));
        let input: Vec<_> = (1..=MAX_FRAMES).map(|n| frame(n as i16 * 500)).collect();
        for f in &input[..MAX_FRAMES - 1] {
            assert!(r.push(f.clone()).unwrap().is_empty());
        }
        let out = r.push(input.last().unwrap().clone()).unwrap();
        assert_eq!(out, input.into_iter().map(|f| (0, f)).collect::<Routed>());
        assert_eq!(r.profiles.centers.len(), 1);
    }

    #[test]
    fn silence_flushes_shorter_turns_without_entering_the_embedding() {
        let mut r = Router::with_extractor(Box::new(|pcm| {
            assert_eq!(pcm.len(), 4 * 4800);
            Ok(Some(vec![0., 1.]))
        }));
        r.profiles.assign(vec![1., 0.], true, true);
        let input = vec![frame(600), frame(2000), frame(600), frame(2000), frame(0)];
        let mut out = vec![];
        for f in &input {
            out.extend(r.push(f.clone()).unwrap());
        }
        assert_eq!(out, input.into_iter().map(|f| (1, f)).collect::<Routed>());
        assert_eq!(r.push(frame(0)).unwrap(), vec![(1, frame(0))]);
    }

    #[test]
    fn quiet_noise_steady_hum_and_clicks_do_not_create_speakers() {
        let mut r = Router::with_extractor(Box::new(|_| panic!("unexpected inference")));
        assert!(r.push(vec![0; 200]).is_err());
        for level in [0, 14, 36] {
            assert_eq!(r.push(frame(level)).unwrap(), vec![(0, frame(level))]);
        }
        assert!(r.push(frame(3000)).unwrap().is_empty());
        assert_eq!(r.push(frame(0)).unwrap().len(), 2);
        for _ in 0..MAX_FRAMES {
            r.push(frame(800)).unwrap();
        }
        assert!(r.profiles.centers.is_empty());
    }
}
