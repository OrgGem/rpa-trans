package vn.orggem.interpret;

import android.annotation.SuppressLint;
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
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Process;
import android.os.SystemClock;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.concurrent.atomic.AtomicBoolean;

/** Single-use, foreground only. The audio worker owns the devices, including their release. */
final class PhoneAudio implements AutoCloseable {
    interface Listener {
        /** Fresh 40 ms packet, mono PCM16LE. Enqueue only, never block on network I/O. */
        void onInput(byte[] pcm);
        void onAudioError(String message);
    }

    private static final int RATE = 24_000;
    private static final int PACKET = RATE * 40 / 1000;
    private static final int MAX_BYTES = RATE * 2 * 2; // Two seconds of translated speech.
    private static final String BLUETOOTH =
            "Hãy chọn tai nghe Bluetooth làm đầu ra đa phương tiện rồi thử lại.";
    private static final String ROUTE_LOST =
            "Đã dừng vì tai nghe Bluetooth bị ngắt hoặc đầu ra âm thanh thay đổi.";
    private static final String MIC = "Không thể thu âm từ micrô điện thoại.";
    private static final String PLAYBACK = "Không thể phát âm thanh qua tai nghe Bluetooth.";

    private final Context context;
    private final AudioManager manager;
    private final boolean voice;
    private final Listener listener;
    private final AtomicBoolean started = new AtomicBoolean();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final ArrayDeque<ByteBuffer> queue = new ArrayDeque<>();
    private int queuedBytes;

    private AudioRecord mic;
    private AudioTrack track;
    private AudioFocusRequest focus;
    private boolean listeningForDisconnect;
    private int outputId;

    private final BroadcastReceiver disconnect = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction())) {
                fail(ROUTE_LOST);
            }
        }
    };

    PhoneAudio(Context context, boolean voice, Listener listener) {
        this.context = context.getApplicationContext();
        this.manager = this.context.getSystemService(AudioManager.class);
        this.voice = voice;
        this.listener = listener;
    }

    private static boolean bluetooth(AudioDeviceInfo device) {
        return device != null && device.isSink()
                && (device.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                || (Build.VERSION.SDK_INT >= 31 && device.getType() == AudioDeviceInfo.TYPE_BLE_HEADSET));
    }

    /** A hint for the UI. The actual active media route must be verified separately. */
    static boolean available(Context context) {
        AudioManager audio = context.getSystemService(AudioManager.class);
        if (audio == null) return false;
        for (AudioDeviceInfo device : audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            if (bluetooth(device)) return true;
        }
        return false;
    }

    /** Called once on a worker after the Activity obtains RECORD_AUDIO. */
    void start() throws Exception {
        if (!started.compareAndSet(false, true)) {
            throw new IllegalStateException("Phiên âm thanh đã bắt đầu.");
        }
        boolean handedOff = false;
        try {
            if (manager == null) throw new Exception(MIC);
            if (closed.get()) return;
            if (voice) openOutput();
            if (closed.get()) return;
            openMic();
            if (closed.get()) return;
            new Thread(this::pump, "interpret-audio").start();
            handedOff = true;
        } catch (SecurityException ex) {
            throw new Exception("Hãy cấp quyền sử dụng micrô.", ex);
        } catch (RuntimeException ex) {
            throw new Exception("Không thể mở thiết bị âm thanh.", ex);
        } finally {
            if (!handedOff) release();
        }
    }

    private static AudioFormat format(int channels) {
        return new AudioFormat.Builder().setSampleRate(RATE).setChannelMask(channels)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build();
    }

    @SuppressLint("MissingPermission") // Permission is requested by the Activity before start().
    private void openMic() throws Exception {
        AudioDeviceInfo builtin = null;
        for (AudioDeviceInfo device : manager.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            if (device.getType() == AudioDeviceInfo.TYPE_BUILTIN_MIC) {
                builtin = device;
                break;
            }
        }
        int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
        if (builtin == null || min <= 0) throw new Exception(MIC);
        mic = new AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.MIC)
                .setAudioFormat(format(AudioFormat.CHANNEL_IN_MONO))
                .setBufferSizeInBytes(Math.max(min, PACKET * 8)).build();
        if (!mic.setPreferredDevice(builtin)) throw new Exception(MIC);
        if (closed.get()) return;
        mic.startRecording();
        if (mic.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) throw new Exception(MIC);
    }

    private void openOutput() throws Exception {
        if (!available(context)) throw new Exception(BLUETOOTH);
        AudioAttributes attributes = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attributes).setWillPauseWhenDucked(true)
                .setOnAudioFocusChangeListener(change -> {
                    if (change < 0) fail("Đã dừng vì ứng dụng khác cần phát âm thanh.");
                }).build();
        if (manager.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            throw new Exception("Chưa thể phát âm thanh. Hãy mở lại ứng dụng và thử lại.");
        }
        IntentFilter filter = new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(disconnect, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            context.registerReceiver(disconnect, filter);
        }
        listeningForDisconnect = true;
        int min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
        if (min <= 0) throw new Exception(PLAYBACK);
        track = new AudioTrack.Builder().setAudioAttributes(attributes)
                .setAudioFormat(format(AudioFormat.CHANNEL_OUT_MONO))
                .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(min).build();

        // Use Android's selected media destination, never guess among paired devices.
        // getRoutedDevice() is meaningful only after playback begins.
        track.play();
        ByteBuffer silence = ByteBuffer.allocate(min);
        long deadline = SystemClock.elapsedRealtime() + 1500;
        while (!closed.get() && SystemClock.elapsedRealtime() < deadline) {
            silence.clear();
            if (track.write(silence, min, AudioTrack.WRITE_NON_BLOCKING) < 0) {
                throw new Exception(PLAYBACK);
            }
            Thread.sleep(10);
            AudioDeviceInfo active = track.getRoutedDevice();
            if (bluetooth(active)) {
                outputId = active.getId();
                return;
            }
        }
        if (!closed.get()) throw new Exception(BLUETOOTH);
    }

    /** Takes ownership of pcm. Never waits for hardware or discards words silently. */
    void play(byte[] pcm) {
        if (!voice || closed.get() || pcm.length == 0) return;
        if ((pcm.length & 1) != 0) {
            fail(PLAYBACK);
            return;
        }
        synchronized (queue) {
            if (closed.get()) return;
            if (pcm.length <= MAX_BYTES - queuedBytes && queue.size() < 256) {
                queue.addLast(ByteBuffer.wrap(pcm));
                queuedBytes += pcm.length;
                return;
            }
        }
        fail("Âm thanh dịch bị trễ. Hãy bắt đầu lại phiên dịch.");
    }

    private ByteBuffer nextOutput() {
        synchronized (queue) {
            ByteBuffer next = queue.pollFirst();
            if (next != null) queuedBytes -= next.remaining();
            return next;
        }
    }

    private void pump() {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);
            short[] samples = new short[PACKET];
            int filled = 0;
            ByteBuffer silence = ByteBuffer.allocate(RATE / 50); // 10 ms in bytes.
            ByteBuffer current = null;
            long lastRead = SystemClock.elapsedRealtime();
            while (!closed.get()) {
                if (voice) {
                    if (current == null || !current.hasRemaining()) current = nextOutput();
                    silence.clear();
                    ByteBuffer output = current == null ? silence : current;
                    AudioDeviceInfo active = track.getRoutedDevice();
                    if (!bluetooth(active) || active.getId() != outputId) {
                        fail(ROUTE_LOST);
                        return;
                    }
                    if (closed.get()) return;
                    int written = track.write(output, Math.min(output.remaining(), silence.capacity()),
                            AudioTrack.WRITE_NON_BLOCKING);
                    if (written < 0) {
                        fail(PLAYBACK);
                        return;
                    }
                }

                int count = mic.read(samples, filled, PACKET - filled, AudioRecord.READ_NON_BLOCKING);
                if (count > 0) lastRead = SystemClock.elapsedRealtime();
                if (count < 0 || SystemClock.elapsedRealtime() - lastRead >= 2000) {
                    fail(MIC);
                    return;
                }
                filled += count;
                if (filled == PACKET) {
                    AudioDeviceInfo source = mic.getRoutedDevice();
                    if (source == null || source.getType() != AudioDeviceInfo.TYPE_BUILTIN_MIC) {
                        fail(MIC);
                        return;
                    }
                    ByteBuffer pcm = ByteBuffer.allocate(PACKET * 2).order(ByteOrder.LITTLE_ENDIAN);
                    pcm.asShortBuffer().put(samples);
                    if (!closed.get()) listener.onInput(pcm.array());
                    filled = 0;
                }
                Thread.sleep(5);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            fail("Phiên âm thanh bị gián đoạn.");
        } catch (RuntimeException ex) {
            fail("Lỗi thiết bị âm thanh. Hãy thử lại.");
        } finally {
            release();
        }
    }

    private void fail(String message) {
        if (closed.compareAndSet(false, true)) listener.onAudioError(message);
    }

    /** No UI-thread join or concurrent release while a native read/write is in flight. */
    @Override public void close() {
        closed.set(true);
        synchronized (queue) {
            queue.clear();
            queuedBytes = 0;
        }
    }

    private void release() {
        close();
        if (track != null) {
            try {
                track.pause();
                track.flush();
            } catch (IllegalStateException ignored) {
                // The route or audio server may already be gone.
            }
            track.release();
        }
        if (mic != null) mic.release();
        if (listeningForDisconnect) context.unregisterReceiver(disconnect);
        if (focus != null) manager.abandonAudioFocusRequest(focus);
    }
}
