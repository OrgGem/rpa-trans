//! JNI only passes bounded PCM packets, UI events, and opaque session IDs.
//! There are no pointers stored in Java and no Java references on DSP workers.
use super::{run, Options, Result, Ui, PACKET};
use jni::{
    objects::{GlobalRef, JByteArray, JClass, JObject, JString, JValue},
    sys::{jboolean, jint, jlong},
    JNIEnv, JavaVM,
};
use std::sync::{
    atomic::{AtomicI64, Ordering},
    Mutex,
};
use tokio::sync::{mpsc, oneshot};

struct Live {
    id: i64,
    mic: mpsc::Sender<Vec<u8>>,
    cancel: oneshot::Sender<()>,
}
static ACTIVE: Mutex<Option<Live>> = Mutex::new(None);
static NEXT: AtomicI64 = AtomicI64::new(1);
const JNI_ERROR: &str = "Không thể giao tiếp với thiết bị.";

struct Android {
    vm: JavaVM,
    engine: GlobalRef,
}

impl Android {
    fn callback(
        &self,
        f: impl FnOnce(&mut JNIEnv, &JObject) -> jni::errors::Result<()>,
    ) -> Result<()> {
        let mut env = self.vm.attach_current_thread().map_err(|_| JNI_ERROR)?;
        env.with_local_frame(8, |env| f(env, self.engine.as_obj()))
            .map_err(|_| {
                let _ = env.exception_clear();
                JNI_ERROR
            })
    }
}

impl Ui for Android {
    fn status(&self, code: i32, message: &str) -> Result<()> {
        self.callback(|env, obj| {
            let s = env.new_string(message)?;
            env.call_method(
                obj,
                "onStatus",
                "(ILjava/lang/String;)V",
                &[JValue::Int(code), JValue::Object(&s)],
            )?;
            Ok(())
        })
    }
    fn text(&self, speaker: usize, original: bool, text: &str) -> Result<()> {
        self.callback(|env, obj| {
            let s = env.new_string(text)?;
            env.call_method(
                obj,
                "onText",
                "(IZLjava/lang/String;)V",
                &[
                    JValue::Int(speaker as jint),
                    JValue::Bool(original.into()),
                    JValue::Object(&s),
                ],
            )?;
            Ok(())
        })
    }
    fn audio(&self, pcm: &[u8]) -> Result<()> {
        self.callback(|env, obj| {
            let data = env.byte_array_from_slice(pcm)?;
            env.call_method(obj, "onVoice", "([B)V", &[JValue::Object(&data)])?;
            Ok(())
        })
    }
}

fn remove(id: i64) {
    if let Ok(mut active) = ACTIVE.lock() {
        if active.as_ref().is_some_and(|s| s.id == id) {
            if let Some(live) = active.take() {
                let _ = live.cancel.send(());
            }
        }
    }
}

fn start(ui: Android, options: Options) -> Result<i64> {
    let id = NEXT.fetch_add(1, Ordering::Relaxed);
    let (mic, rx) = mpsc::channel(50);
    let (cancel, mut done) = oneshot::channel();
    {
        let mut active = ACTIVE.lock().map_err(|_| JNI_ERROR)?;
        if active.is_some() {
            return Err("Đã có phiên đang chạy.");
        }
        *active = Some(Live { id, mic, cancel });
    }
    let worker = std::thread::Builder::new()
        .name("rpa-realtime".into())
        .spawn(move || {
            let execute = || -> Result<()> {
                let _guard = ui.vm.attach_current_thread().map_err(|_| JNI_ERROR)?;
                let runtime = tokio::runtime::Builder::new_current_thread()
                    .enable_all()
                    .build()
                    .map_err(|_| JNI_ERROR)?;
                runtime.block_on(async {
                    // Explicit Stop or app background discards pending audio, including on reconnect.
                    tokio::select! {
                        biased;
                        _ = &mut done => Ok(()),
                        outcome = run(&ui,options,rx) => outcome,
                    }
                })
            };
            let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(execute))
                .unwrap_or(Err(JNI_ERROR));
            if let Err(e) = result {
                let _ = ui.status(2, e);
            }
            remove(id);
        });
    if worker.is_err() {
        remove(id);
        return Err(JNI_ERROR);
    }
    Ok(id)
}

#[no_mangle]
pub extern "system" fn Java_vn_orggem_interpret_Engine_start(
    mut env: JNIEnv,
    engine: JObject,
    key: JString,
    source: jint,
    mode: jint,
    voice: jboolean,
    path: JString,
) -> jlong {
    let prepare = || -> Option<jlong> {
        let secret: String = env.get_string(&key).ok()?.into();
        let dir: String = env.get_string(&path).ok()?.into();
        let ui = Android {
            vm: env.get_java_vm().ok()?,
            engine: env.new_global_ref(engine).ok()?,
        };
        let opts = Options::parse(secret, source, mode, voice != 0, dir).ok()?;
        start(ui, opts).ok()
    };
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(prepare))
        .ok()
        .flatten()
        .unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_vn_orggem_interpret_Engine_push(
    env: JNIEnv,
    _engine: JObject,
    id: jlong,
    frame: JByteArray,
) -> jboolean {
    if env.get_array_length(&frame).ok() != Some(PACKET as jint) {
        return 0;
    }
    let Ok(packet) = env.convert_byte_array(frame) else {
        return 0;
    };
    let Ok(active) = ACTIVE.lock() else {
        return 0;
    };
    active
        .as_ref()
        .is_some_and(|s| s.id == id && s.mic.try_send(packet).is_ok())
        .into()
}

#[no_mangle]
pub extern "system" fn Java_vn_orggem_interpret_Engine_stop(
    _env: JNIEnv,
    _engine: JObject,
    id: jlong,
) {
    remove(id);
}

// The RTC device supplies little-endian 10 ms buffers. Measure the first
// non-quiet audio without retaining samples or gating playback on detection.
fn rms(pcm: &[i8]) -> i32 {
    let samples = pcm.as_chunks::<2>().0;
    if samples.is_empty() {
        return 0;
    }
    let energy: i64 = samples
        .iter()
        .map(|&[a, b]| {
            let x = i16::from_le_bytes([a as u8, b as u8]) as i64;
            x * x
        })
        .sum();
    (energy as f64 / samples.len() as f64).sqrt() as i32
}

#[no_mangle]
pub extern "system" fn Java_vn_orggem_interpret_Engine_pcmLevel(
    env: JNIEnv,
    _class: JClass,
    frame: JByteArray,
) -> jint {
    let mut block = [0i8; 4096];
    let Ok(size) = env.get_array_length(&frame) else {
        return 0;
    };
    if size <= 0 || size % 2 != 0 || size as usize > block.len() {
        return 0;
    }
    let slice = &mut block[..size as usize];
    if env.get_byte_array_region(&frame, 0, slice).is_err() {
        return 0;
    }
    rms(slice)
}

#[cfg(test)]
mod tests {
    #[test]
    fn rtc_level_handles_full_scale_audio_and_silence() {
        assert_eq!(super::rms(&[0; 960]), 0);
        assert_eq!(super::rms(&[0, -128].repeat(480)), 32768);
        assert_eq!(super::rms(&[0, 4, 0, -4]), 1024);
    }
}
