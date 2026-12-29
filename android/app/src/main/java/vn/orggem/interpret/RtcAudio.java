package vn.orggem.interpret;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioRouting;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import org.webrtc.audio.JavaAudioDeviceModule;
import org.webrtc.audio.JavaAudioDeviceModule.AudioRecordStartErrorCode;
import org.webrtc.audio.JavaAudioDeviceModule.AudioTrackStartErrorCode;

import java.io.IOException;
import java.lang.reflect.Field;

/** WebRTC owns both devices. Open both muted and check their real media routes before use. */
final class RtcAudio implements AutoCloseable, JavaAudioDeviceModule.AudioRecordErrorCallback,
        JavaAudioDeviceModule.AudioTrackErrorCallback {
    private static final String MIC = "Không mở được micrô điện thoại. Hãy kiểm tra quyền micrô và thử lại.";
    private static final String BT = "Hãy chọn tai nghe Bluetooth làm đầu ra đa phương tiện hoặc tắt giọng AI.";
    private static final String LOST = "Đã dừng vì tai nghe bị ngắt hoặc đầu ra âm thanh thay đổi.";
    private static final long START_TIMEOUT_MS = 3000;

    private final Context app;
    private final AudioManager manager;
    private final boolean voice;
    private final Engine.Listener listener;
    private final RtcMetrics metrics;
    private final Handler main = new Handler(Looper.getMainLooper());
    private JavaAudioDeviceModule module;
    private AudioFocusRequest focus;
    private boolean registered;
    private Field recordField, trackField;
    private AudioRecord record;
    private AudioTrack track;
    private int outputId = -1;
    private long deadline;
    private volatile long lastCapture, lastPlayout;
    private volatile boolean enabled, stopped;

    private final BroadcastReceiver noisy = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction())) fail(LOST);
        }
    };
    private final Runnable inspect = this::check;
    private final AudioRouting.OnRoutingChangedListener routing = device -> check();

    RtcAudio(Context context, boolean voice, Engine.Listener listener, RtcMetrics metrics) {
        this.app = context.getApplicationContext();
        this.manager = app.getSystemService(AudioManager.class);
        this.voice = voice;
        this.listener = listener;
        this.metrics = metrics;
    }

    // The pinned SDK exposes its own audio wrappers but not their routed devices.
    // Reflect only on those two SDK fields. We never access Android private APIs.
    static Field routeField(boolean output) throws ReflectiveOperationException {
        Class<?> wrapper = JavaAudioDeviceModule.class.getField(output ? "audioOutput" : "audioInput").getType();
        Field field = wrapper.getDeclaredField(output ? "audioTrack" : "audioRecord");
        if (field.getType() != (output ? AudioTrack.class : AudioRecord.class)) {
            throw new NoSuchFieldException();
        }
        field.setAccessible(true);
        return field;
    }

    JavaAudioDeviceModule create() throws IOException {
        if (manager == null || stopped) throw new IOException(MIC);
        AudioDeviceInfo builtin = null;
        for (AudioDeviceInfo device : manager.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            if (device.getType() == AudioDeviceInfo.TYPE_BUILTIN_MIC) {
                builtin = device;
                break;
            }
        }
        if (builtin == null) throw new IOException(MIC);
        try {
            recordField = routeField(false);
            if (voice) trackField = routeField(true);
        } catch (ReflectiveOperationException | RuntimeException e) {
            throw new IOException("Không kiểm tra được thiết bị âm thanh. Hãy thử Dịch nhanh.");
        }
        AudioAttributes.Builder attributes = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH);
        if (Build.VERSION.SDK_INT >= 29) {
            attributes.setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE);
        }
        AudioAttributes media = attributes.build();
        if (voice) requestFocus(media);
        JavaAudioDeviceModule.Builder builder = JavaAudioDeviceModule.builder(app)
                .setAudioSource(MediaRecorder.AudioSource.MIC)
                .setAudioFormat(AudioFormat.ENCODING_PCM_16BIT)
                .setUseStereoInput(false).setUseStereoOutput(false)
                .setUseLowLatency(true).setEnableVolumeLogger(false)
                .setAudioAttributes(media)
                .setAudioRecordErrorCallback(this)
                .setSamplesReadyCallback(samples -> {
                    lastCapture = SystemClock.elapsedRealtime();
                    if (enabled) metrics.input(samples.getData());
                });
        if (voice) {
            builder.setAudioTrackErrorCallback(this).setPlaybackSamplesReadyCallback(samples -> {
                lastPlayout = SystemClock.elapsedRealtime();
                if (enabled) metrics.output(samples.getData());
            });
        }
        module = builder.createAudioDeviceModule();
        module.setSpeakerMute(true);
        module.setMicrophoneMute(true);
        module.setPreferredInputDevice(builtin);
        if (stopped) throw new IOException(MIC);
        return module;
    }

    private void requestFocus(AudioAttributes attributes) throws IOException {
        if (!PhoneAudio.available(app)) throw new IOException(BT);
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attributes).setWillPauseWhenDucked(true)
                .setOnAudioFocusChangeListener(change -> {
                    if (change < 0) fail("Đã dừng vì ứng dụng khác cần phát âm thanh.");
                }, main).build();
        if (manager.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            throw new IOException("Chưa thể phát âm thanh. Hãy thử lại khi ứng dụng ở phía trước.");
        }
        IntentFilter filter = new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(noisy, filter, Context.RECEIVER_NOT_EXPORTED);
        else app.registerReceiver(noisy, filter);
        registered = true;
    }

    static boolean headset(int type, boolean sink, int id, int pinned) {
        return sink && id > 0 && (pinned < 0 || id == pinned)
                && (type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                || (Build.VERSION.SDK_INT >= 31 && type == AudioDeviceInfo.TYPE_BLE_HEADSET));
    }

    void connected() {
        if (stopped) return;
        deadline = SystemClock.elapsedRealtime() + START_TIMEOUT_MS;
        main.post(inspect);
    }

    // Query routes away from WebRTC's 10 ms media threads. Routing callbacks trigger
    // immediate checks; a periodic check also catches stalled or replaced devices.
    private synchronized void check() {
        main.removeCallbacks(inspect);
        if (stopped) return;
        long now = SystemClock.elapsedRealtime();
        boolean inputOk = false, outputOk = !voice;
        try {
            if (lastCapture != 0 && now - lastCapture < 1500) {
                AudioRecord active = (AudioRecord) recordField.get(module.audioInput);
                if (active != null) {
                    AudioDeviceInfo device = active.getRoutedDevice();
                    inputOk = device != null && device.getType() == AudioDeviceInfo.TYPE_BUILTIN_MIC;
                    if (record == null && inputOk) {
                        record = active;
                        record.addOnRoutingChangedListener(routing, main);
                    }
                    inputOk &= active == record;
                }
            }
            if (voice && lastPlayout != 0 && now - lastPlayout < 1500) {
                AudioTrack active = (AudioTrack) trackField.get(module.audioOutput);
                if (active != null) {
                    AudioDeviceInfo device = active.getRoutedDevice();
                    outputOk = device != null && headset(device.getType(), device.isSink(), device.getId(), outputId);
                    if (track == null && outputOk) {
                        track = active;
                        outputId = device.getId();
                        track.addOnRoutingChangedListener(routing, main);
                    }
                    outputOk &= active == track;
                }
            }
        } catch (IllegalAccessException | RuntimeException e) {
            fail("Không xác minh được đường âm thanh. Hãy thử Dịch nhanh.");
            return;
        }
        if (!inputOk || !outputOk) {
            if (enabled || now >= deadline) {
                fail(!inputOk ? MIC : enabled ? LOST : BT);
                return;
            }
        } else if (!enabled) {
            if (voice) module.setSpeakerMute(false);
            module.setMicrophoneMute(false);
            enabled = true;
            listener.onStatus(3, "Đang dịch trực tiếp");
        }
        if (!stopped) main.postDelayed(inspect, enabled ? 100 : 20);
    }

    private synchronized void fail(String message) {
        if (stopped) return;
        mute();
        listener.onStatus(2, message);
    }

    // A terminal transition. A late connection or routing callback cannot unmute.
    synchronized void mute() {
        if (stopped) return;
        stopped = true;
        enabled = false;
        main.removeCallbacks(inspect);
        if (module != null) {
            module.setSpeakerMute(true);
            module.setMicrophoneMute(true);
        }
    }

    @Override public void close() {
        mute();
        if (registered) {
            registered = false;
            try { app.unregisterReceiver(noisy); } catch (RuntimeException ignored) {}
        }
        if (record != null) {
            try { record.removeOnRoutingChangedListener(routing); } catch (RuntimeException ignored) {}
        }
        if (track != null) {
            try { track.removeOnRoutingChangedListener(routing); } catch (RuntimeException ignored) {}
        }
        if (focus != null) {
            try { manager.abandonAudioFocusRequest(focus); } catch (RuntimeException ignored) {}
            focus = null;
        }
        if (module != null) {
            module.release();
            module = null;
        }
    }

    @Override public void onWebRtcAudioRecordInitError(String detail) { fail(MIC); }
    @Override public void onWebRtcAudioRecordStartError(AudioRecordStartErrorCode code, String detail) { fail(MIC); }
    @Override public void onWebRtcAudioRecordError(String detail) { fail(MIC); }
    @Override public void onWebRtcAudioTrackInitError(String detail) { fail(BT); }
    @Override public void onWebRtcAudioTrackStartError(AudioTrackStartErrorCode code, String detail) { fail(BT); }
    @Override public void onWebRtcAudioTrackError(String detail) { fail(BT); }
}
