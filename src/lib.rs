//! RPA Trans: Android handles the UI, device I/O and the API key exchange.
mod bridge;
#[cfg(feature = "local-models")]
mod isolate;
mod render;
#[cfg(any(test, feature = "local-models"))]
mod speaker;
mod wire;

use futures_util::future::try_join_all;
use render::{Filter, Playback, Source};
use std::{
    future::Future,
    time::{Duration, Instant},
};
use tokio::{
    sync::{mpsc, oneshot},
    time::{interval, timeout, MissedTickBehavior},
};
use wire::Delta;

type Result<T> = std::result::Result<T, &'static str>;
const PACKET: usize = 1920; // 40 ms at 24 kHz PCM16LE
const FRAME: usize = PACKET * 5;
const BUSY: &str = "Xử lý không kịp âm thanh. Hãy thử chế độ Nhanh hoặc kiểm tra mạng.";
const MIC: &str = "Không nhận được âm thanh từ micrô.";
const MODEL: &str = "Không thể khởi tạo bộ tách giọng. Hãy thử chế độ Nhanh.";

#[derive(Clone, Copy, Debug, PartialEq)]
enum Mode {
    Fast,
    Turns,
    Overlap,
}
impl Mode {
    fn lanes(self) -> usize {
        if self == Self::Fast {
            1
        } else {
            3
        }
    }
}

struct Options {
    secret: String,
    source: Source,
    mode: Mode,
    voice: bool,
    dir: String,
}

impl Options {
    fn parse(secret: String, source: i32, mode: i32, voice: bool, dir: String) -> Result<Self> {
        if !(8..=4096).contains(&secret.len())
            || !secret.starts_with("ek_")
            || !secret.bytes().all(|b| b.is_ascii_graphic())
        {
            return Err("Mã phiên không hợp lệ. Hãy bắt đầu dịch lại.");
        }
        let source = match source {
            0 => Source::Auto,
            1 => Source::English,
            2 => Source::Chinese,
            _ => return Err("Ngôn ngữ không hợp lệ."),
        };
        let mode = match mode {
            0 => Mode::Fast,
            1 if cfg!(feature = "local-models") => Mode::Turns,
            2 if cfg!(feature = "local-models") => Mode::Overlap,
            _ => return Err("Chế độ không hợp lệ."),
        };
        Ok(Self {
            secret,
            source,
            mode,
            voice,
            dir,
        })
    }
}

trait Ui {
    fn status(&self, code: i32, message: &str) -> Result<()>;
    fn text(&self, speaker: usize, original: bool, text: &str) -> Result<()>;
    fn audio(&self, pcm: &[u8]) -> Result<()>;
}

type Mic = mpsc::Receiver<Vec<u8>>;
type Tracks = Vec<Vec<u8>>;

async fn next_packet(mic: &mut Mic) -> Result<Vec<u8>> {
    let p = timeout(Duration::from_secs(6), mic.recv())
        .await
        .map_err(|_| MIC)?
        .ok_or(MIC)?;
    if p.len() != PACKET {
        return Err(MIC);
    }
    Ok(p)
}

// Count samples, not timers. No sample, countdown or model warmup data enters a socket.
async fn references(ui: &impl Ui, mic: &mut Mic) -> Result<Tracks> {
    ui.status(0, "Chuẩn bị thu mẫu giọng trên điện thoại")?;
    let mut samples = Vec::new();
    for name in ['A', 'B', 'C'] {
        let mut sample = Vec::with_capacity(PACKET * 100);
        for second in (1..=7).rev() {
            let message = if second > 4 {
                format!("Người {name} chuẩn bị · {} giây", second - 4)
            } else {
                format!("Chỉ người {name} nói liên tục · {second} giây")
            };
            ui.status(1, &message)?;
            for _ in 0..25 {
                let packet = next_packet(mic).await?;
                if second <= 4 {
                    sample.extend_from_slice(&packet);
                }
            }
        }
        samples.push(sample);
    }
    Ok(samples)
}

async fn discard_until<T>(mic: &mut Mic, ready: impl Future<Output = Result<T>>) -> Result<T> {
    tokio::pin!(ready);
    loop {
        tokio::select! {
            biased;
            result = &mut ready => {
                while mic.try_recv().is_ok() {}
                return result;
            }
            packet = mic.recv() => { packet.ok_or(MIC)?; }
        }
    }
}

enum Processor {
    Fast,
    #[cfg(feature = "local-models")]
    Turns(speaker::Router),
    #[cfg(feature = "local-models")]
    Overlap(isolate::Isolator),
}

#[cfg(any(test, feature = "local-models"))]
fn solo(speaker: usize, frame: Vec<u8>) -> Tracks {
    let mut frames = vec![vec![0; FRAME]; 3];
    frames[speaker] = frame;
    frames
}

impl Processor {
    fn init(mode: Mode, _dir: &str, _samples: Tracks) -> Result<Self> {
        match mode {
            Mode::Fast => Ok(Self::Fast),
            #[cfg(feature = "local-models")]
            Mode::Turns => Ok(Self::Turns(speaker::Router::new(&format!(
                "{_dir}/camp.onnx"
            ))?)),
            #[cfg(feature = "local-models")]
            Mode::Overlap => Ok(Self::Overlap(isolate::Isolator::new(_dir, _samples)?)),
            #[cfg(not(feature = "local-models"))]
            Mode::Turns | Mode::Overlap => Err(MODEL),
        }
    }

    fn process(&mut self, frame: Vec<u8>) -> Result<Vec<Tracks>> {
        match self {
            Self::Fast => Ok(vec![vec![frame]]),
            #[cfg(feature = "local-models")]
            Self::Turns(router) => Ok(router
                .push(frame)?
                .into_iter()
                .map(|(who, f)| solo(who, f))
                .collect()),
            #[cfg(feature = "local-models")]
            Self::Overlap(filter) => Ok(filter.push(frame)?.into_iter().map(Vec::from).collect()),
        }
    }
}

struct Worker {
    send: mpsc::Sender<Vec<u8>>,
    recv: mpsc::Receiver<Result<Tracks>>,
}

impl Worker {
    async fn start(mode: Mode, dir: String, refs: Tracks) -> Result<Self> {
        let (send, mut input) = mpsc::channel(25);
        let (out, recv) = mpsc::channel(30);
        let (tx, rx) = oneshot::channel();
        // Dedicated CPU worker. Never block the audio, UI or WebSocket threads on ONNX.
        std::thread::Builder::new()
            .name("rpa-speech".into())
            .spawn(move || {
                let mut processor = match Processor::init(mode, &dir, refs) {
                    Ok(model) => model,
                    Err(e) => {
                        let _ = tx.send(Err(e));
                        return;
                    }
                };
                if tx.send(Ok(())).is_err() {
                    return;
                }
                while let Some(frame) = input.blocking_recv() {
                    if out.is_closed() {
                        return;
                    }
                    match processor.process(frame) {
                        Ok(batch) => {
                            for tracks in batch {
                                if out.blocking_send(Ok(tracks)).is_err() {
                                    return;
                                }
                            }
                        }
                        Err(e) => {
                            let _ = out.blocking_send(Err(e));
                            return;
                        }
                    }
                }
            })
            .map_err(|_| MODEL)?;
        timeout(Duration::from_secs(90), rx)
            .await
            .map_err(|_| MODEL)?
            .map_err(|_| MODEL)??;
        Ok(Self { send, recv })
    }
}

async fn run(ui: &impl Ui, opt: Options, mut mic: Mic) -> Result<()> {
    let refs = if opt.mode == Mode::Overlap {
        references(ui, &mut mic).await?
    } else {
        Vec::new()
    };
    if opt.mode != Mode::Fast {
        ui.status(1, "Đang tải mô hình giọng nói trên máy…")?;
    }
    let mut worker = discard_until(&mut mic, Worker::start(opt.mode, opt.dir, refs)).await?;
    ui.status(1, "Đang kết nối với OpenAI…")?;
    let count = opt.mode.lanes();
    let sockets = discard_until(&mut mic, async {
        timeout(
            Duration::from_secs(20),
            try_join_all((0..count).map(|_| wire::connect(&opt.secret))),
        )
        .await
        .map_err(|_| "Kết nối quá lâu. Hãy thử lại.")?
    })
    .await?;
    drop(opt.secret);
    let (tx, mut events) = mpsc::channel(100);
    let mut lanes = vec![];
    let mut filters = vec![];
    for (lane, socket) in sockets.into_iter().enumerate() {
        let server = tx.clone();
        let (send, rx) = mpsc::channel(20);
        lanes.push(send);
        filters.push(Filter::new(opt.source));
        tokio::spawn(async move {
            if let Err(e) = wire::pump(socket, lane, rx, server.clone()).await {
                let _ = server.send((lane, Err(e))).await;
            }
        });
    }
    drop(tx);
    if opt.mode != Mode::Overlap {
        ui.status(0, "Đang mở micrô…")?;
    }
    ui.status(3, "Đang dịch trực tiếp")?;
    let mut output = Playback::default();
    let mut clock = interval(Duration::from_millis(40));
    clock.set_missed_tick_behavior(MissedTickBehavior::Skip);
    let mut frame = Vec::with_capacity(FRAME);
    let mut last_input = Instant::now();
    loop {
        tokio::select! {
            packet = mic.recv() => {
                let packet = packet.ok_or(MIC)?;
                if packet.len()!=PACKET {return Err(MIC);}
                last_input = Instant::now();
                frame.extend_from_slice(&packet);
                if frame.len()==FRAME {
                    worker.send.try_send(std::mem::replace(&mut frame,Vec::with_capacity(FRAME))).map_err(|_|BUSY)?;
                }
            }
            routed = worker.recv.recv() => {
                let tracks = routed.ok_or(MODEL)??;
                if tracks.len()!=count {return Err(MODEL);}
                for (lane,pcm) in lanes.iter().zip(tracks) {
                    if pcm.len()!=FRAME {return Err(MODEL);}
                    lane.try_send(pcm).map_err(|_|BUSY)?;
                }
            }
            reply = events.recv() => {
                let (lane, response) = reply.ok_or("Phiên dịch đã đóng.")?;
                for delta in filters[lane].process(response?,Instant::now()) {
                    match delta {
                        Delta::Input(s)=>ui.text(lane,true,&s)?,
                        Delta::Translation(s)=>ui.text(lane,false,&s)?,
                        Delta::Speech(pcm) if opt.voice && count==1=>ui.audio(&pcm)?,
                        Delta::Speech(pcm) if opt.voice=>output.add(lane,&pcm)?,
                        _=>()
                    }
                }
            }
            _ = clock.tick() => {
                if last_input.elapsed()>Duration::from_secs(6) {return Err(MIC);}
                if let Some(pcm) = output.tick() {ui.audio(&pcm)?;}
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    struct TestUi;
    impl Ui for TestUi {
        fn status(&self, _: i32, _: &str) -> Result<()> {
            Ok(())
        }
        fn text(&self, _: usize, _: bool, _: &str) -> Result<()> {
            panic!("unexpected text")
        }
        fn audio(&self, _: &[u8]) -> Result<()> {
            panic!("unexpected audio")
        }
    }

    #[test]
    fn rejects_long_lived_keys_and_invalid_options() {
        for token in ["", "sk-invalid", "ek_a b c", "ek_xx\r\nxx"] {
            assert!(Options::parse(token.into(), 0, 0, true, String::new()).is_err());
        }
        assert!(Options::parse("ek_testing".into(), 3, 0, true, String::new()).is_err());
    }

    #[test]
    fn only_model_builds_accept_group_sessions() {
        for source in 0..=2 {
            let parse =
                |mode| Options::parse("ek_testing".into(), source, mode, true, String::new());
            assert_eq!(parse(0).unwrap().mode.lanes(), 1);
            for mode in [1, 2] {
                assert_eq!(parse(mode).is_ok(), cfg!(feature = "local-models"));
            }
        }
    }

    #[tokio::test]
    async fn enrollment_never_includes_countdown_or_other_speaker() {
        let (tx, mut rx) = mpsc::channel(600);
        for speaker in 1..=3 {
            for i in 0..175 {
                tx.send(vec![if i < 75 { 0 } else { speaker }; PACKET])
                    .await
                    .unwrap();
            }
        }
        let refs = references(&TestUi, &mut rx).await.unwrap();
        assert_eq!(refs.len(), 3);
        for (index, pcm) in refs.iter().enumerate() {
            assert_eq!(*pcm, vec![index as u8 + 1; 192000]);
        }
        assert!(rx.is_empty());
    }

    #[tokio::test]
    async fn fast_worker_keeps_silence_and_original_bytes() {
        let mut w = Worker::start(Mode::Fast, String::new(), Vec::new())
            .await
            .unwrap();
        for b in [0, 1, 255] {
            w.send.send(vec![b; FRAME]).await.unwrap();
            assert_eq!(w.recv.recv().await.unwrap().unwrap(), vec![vec![b; FRAME]]);
        }
    }
    #[test]
    fn only_one_stream_gets_each_turn() {
        for id in [0, 1, 2, 1, 0] {
            let batch = solo(id, vec![13; FRAME]);
            for (lane, pcm) in batch.iter().enumerate() {
                assert_eq!(*pcm, vec![if id == lane { 13 } else { 0 }; FRAME]);
            }
        }
    }
}
