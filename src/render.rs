//! Independent gates per speaker, followed by a single non-mixing playback queue.
use crate::{wire::Delta, Result, FRAME};
use std::{
    collections::VecDeque,
    time::{Duration, Instant},
};

#[derive(Debug, Clone, Copy, PartialEq)]
pub enum Source {
    Auto,
    English,
    Chinese,
}

/// The translation API has no source-language lock. Filter the *local results*
/// using the original transcript. Deltas on the two timelines are asynchronous.
pub struct Filter {
    target: Source,
    recent: String,
    last: Option<Instant>,
    allow: Option<bool>,
    pending: VecDeque<Delta>,
    pending_bytes: usize,
}

impl Filter {
    pub fn new(target: Source) -> Self {
        Self {
            target,
            recent: String::new(),
            last: None,
            allow: None,
            pending: VecDeque::new(),
            pending_bytes: 0,
        }
    }

    pub fn process(&mut self, delta: Delta, now: Instant) -> Vec<Delta> {
        if self.target == Source::Auto {
            return vec![delta];
        }
        if let Delta::Input(ref text) = delta {
            let boundary = self
                .recent
                .trim_end()
                .ends_with(['.', '?', '!', '。', '！', '？', '\n']);
            if self
                .last
                .is_some_and(|t| now.duration_since(t) > Duration::from_secs(2))
                || boundary
            {
                self.recent.clear();
                self.allow = None;
            }
            self.last = Some(now);
            self.recent.push_str(text);
            if let Some((i, _)) = self.recent.char_indices().rev().nth(95) {
                self.recent.drain(..i);
            }
            let han = self
                .recent
                .chars()
                .any(|c| matches!(c,'\u{3400}'..='\u{9fff}'|'\u{20000}'..='\u{2fa1f}'));
            let latin = self
                .recent
                .chars()
                .filter(|c| c.is_ascii_alphabetic())
                .count();
            self.allow = match self.target {
                Source::Chinese if han => Some(true),
                Source::Chinese if latin >= 5 => Some(false),
                Source::English if han => Some(false),
                Source::English if latin >= 2 => {
                    // API-only builds can filter based on the transcript's
                    // script, but never load a local language classifier.
                    let latin_only = self
                        .recent
                        .chars()
                        .all(|c| c.is_ascii() || "’“”…".contains(c));
                    #[cfg(feature = "whatlang")]
                    let english = match whatlang::detect(&self.recent) {
                        Some(info) if info.is_reliable() || latin >= 18 => {
                            info.lang() == whatlang::Lang::Eng
                        }
                        _ => latin_only,
                    };
                    #[cfg(not(feature = "whatlang"))]
                    let english = latin_only;
                    Some(english)
                }
                _ => self.allow,
            };
            // The user can still see what the recognizer heard when a filter suppresses playback.
            let mut ready = vec![delta];
            if let Some(allow) = self.allow {
                if allow {
                    ready.extend(self.pending.drain(..));
                }
                self.pending.clear();
                self.pending_bytes = 0;
            }
            return ready;
        }
        match self.allow {
            Some(true) => vec![delta],
            Some(false) => vec![],
            None => {
                self.pending_bytes += match &delta {
                    Delta::Speech(bytes) => bytes.len(),
                    Delta::Translation(t) => t.len(),
                    _ => 0,
                };
                if self.pending_bytes > 10 * FRAME || self.pending.len() >= 80 {
                    self.pending.clear();
                    self.pending_bytes = 0;
                } else {
                    self.pending.push_back(delta);
                }
                vec![]
            }
        }
    }
}

const TICK: usize = FRAME / 5; // 40 ms
const GAP: usize = 6;
const BACKLOG: usize = 25 * 12;

#[derive(Default)]
struct Lane {
    queue: VecDeque<Vec<u8>>,
    tail: usize,
    partial: Vec<u8>,
}

#[derive(Default)]
pub struct Playback {
    lanes: [Lane; 3],
    active: usize,
    idle: usize,
    waiting: VecDeque<usize>,
}

impl Playback {
    // The server can send silence even when a speaker has no translation.
    // Keep a short tail and discard extended silence, never sum PCM samples.
    pub fn add(&mut self, speaker: usize, pcm: &[u8]) -> Result<()> {
        let lane = &mut self.lanes[speaker];
        lane.partial.extend_from_slice(pcm);
        let full = lane.partial.len() / TICK * TICK;
        for part in lane.partial[..full].as_chunks::<TICK>().0 {
            let audible = part
                .as_chunks::<2>()
                .0
                .iter()
                .any(|b| i16::from_le_bytes([b[0], b[1]]).unsigned_abs() > 90);
            if audible {
                lane.tail = GAP;
            } else if lane.tail > 0 {
                lane.tail -= 1;
            } else {
                continue;
            }
            if lane.queue.len() >= BACKLOG {
                return Err("Bản dịch bị chậm hơn 12 giây. Hãy thử chế độ Nhanh.");
            }
            if speaker != self.active && !self.waiting.contains(&speaker) {
                self.waiting.push_back(speaker);
            }
            // Empty vectors are explicit sentence breaks. Release the lane here
            // even if a later sentence from the same speaker is already buffered.
            if !audible && lane.tail == 0 {
                lane.queue.push_back(Vec::new());
            } else {
                lane.queue.push_back(part.to_vec());
            }
        }
        lane.partial.drain(..full);
        Ok(())
    }

    pub fn tick(&mut self) -> Option<Vec<u8>> {
        for _ in 0..3 {
            if let Some(block) = self.lanes[self.active].queue.pop_front() {
                if !block.is_empty() {
                    self.idle = 0;
                    return Some(block);
                }
                self.idle = GAP;
            } else if self.idle < GAP {
                self.idle += 1;
                return None;
            }
            let next = self.waiting.pop_front()?;
            if !self.lanes[self.active].queue.is_empty() {
                self.waiting.push_back(self.active);
            }
            self.active = next;
        }
        None
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn filters_results_per_speaker_and_preserves_delta_spacing() {
        let mut cn = Filter::new(Source::Chinese);
        let mut en = Filter::new(Source::English);
        let now = Instant::now();
        assert!(cn
            .process(Delta::Translation(" chào".into()), now)
            .is_empty());
        assert_eq!(
            cn.process(Delta::Input("你好。".into()), now),
            vec![
                Delta::Input("你好。".into()),
                Delta::Translation(" chào".into())
            ]
        );
        cn.process(Delta::Input("Good morning".into()), now);
        assert!(cn.process(Delta::Speech(vec![1, 1]), now).is_empty());
        en.process(Delta::Input("What time is it?".into()), now);
        assert_eq!(
            en.process(Delta::Translation("Mấy giờ?".into()), now).len(),
            1
        );
        en.process(Delta::Input("下午".into()), now);
        assert!(en
            .process(Delta::Translation("Buổi chiều".into()), now)
            .is_empty());
    }

    #[test]
    fn three_speakers_never_mix_or_interleave_and_silence_does_not_back_up() {
        let mut p = Playback::default();
        for who in 0..3 {
            p.add(who, &vec![0; FRAME * 80]).unwrap();
            p.add(who, &vec![who as u8 + 1; TICK / 2]).unwrap();
            p.add(who, &vec![who as u8 + 1; TICK * 4 + TICK / 2])
                .unwrap();
            p.add(who, &vec![0; FRAME * 2]).unwrap();
        }
        let blocks: Vec<_> = (0..60)
            .filter_map(|_| p.tick())
            .filter(|b| b[0] != 0)
            .map(|b| {
                assert!(b.iter().all(|v| *v == b[0]));
                b[0]
            })
            .collect();
        assert_eq!(blocks, [vec![1; 5], vec![2; 5], vec![3; 5]].concat());
    }

    #[test]
    fn too_much_speech_is_an_error() {
        assert!(Playback::default()
            .add(0, &vec![1; TICK * (BACKLOG + 1)])
            .is_err());
    }
}
