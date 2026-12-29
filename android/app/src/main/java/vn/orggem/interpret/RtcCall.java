package vn.orggem.interpret;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.webrtc.AudioSource;
import org.webrtc.AudioTrack;
import org.webrtc.DataChannel;
import org.webrtc.IceCandidate;
import org.webrtc.Logging;
import org.webrtc.MediaConstraints;
import org.webrtc.MediaStream;
import org.webrtc.PeerConnection;
import org.webrtc.PeerConnectionFactory;
import org.webrtc.SdpObserver;
import org.webrtc.SessionDescription;

import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** One WebRTC session. Native media runs independently of all text and UI callbacks. */
final class RtcCall implements Session.LiveCall, PeerConnection.Observer, DataChannel.Observer {
    private static final String CONNECTION =
            "Không kết nối được WebRTC. Hãy kiểm tra mạng hoặc chọn Dịch nhanh.";
    private static final String INTERRUPTED =
            "Kết nối Ultra Live bị gián đoạn. Hãy bắt đầu lại hoặc chọn Dịch nhanh.";
    private static boolean initialized;

    private final Context app;
    private final boolean voice;
    private final Executor worker;
    private final Handler timer = new Handler(Looper.getMainLooper());
    private final Engine.Listener listener;
    private final Consumer<String> display;
    private final RtcMetrics metrics;
    private final RtcAudio audio;
    private final RtcSignaling signaling = new RtcSignaling();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Runnable timeout = () -> fail(CONNECTION);
    private volatile Step pending;
    // All native resource creation and disposal runs on the session's serial worker.
    private PeerConnectionFactory factory;
    private PeerConnection peer;
    private AudioSource source;
    private AudioTrack microphone;
    private DataChannel events;
    private boolean connected;

    RtcCall(Context context, boolean voice, Executor worker, Engine.Listener listener,
            Consumer<String> display) {
        this.app = context.getApplicationContext();
        this.voice = voice;
        this.worker = worker;
        this.listener = listener;
        this.display = display;
        metrics = new RtcMetrics(voice);
        audio = new RtcAudio(app, voice, listener, metrics);
    }

    // A missing callback inside JNI_OnLoad can abort the process before Java
    // can catch an exception. Check its signature without invoking it ourselves.
    static boolean hasBootstrap(ClassLoader loader) {
        try {
            Class<?> bootstrap = loader.loadClass("org.jni_zero.JniZero");
            Method init = bootstrap.getDeclaredMethod("init");
            return Modifier.isStatic(init.getModifiers()) && init.getReturnType() == Object[].class;
        } catch (ReflectiveOperationException | SecurityException | LinkageError unavailable) {
            return false;
        }
    }

    private static synchronized void initialize(Context app) throws IOException {
        if (initialized) return;
        if (!hasBootstrap(app.getClassLoader())) {
            throw new IOException("Thiếu thành phần khởi động WebRTC. Hãy cập nhật ứng dụng hoặc chọn Dịch nhanh.");
        }
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(app)
                .setEnableInternalTracer(false)
                .setInjectableLogger((message, severity, tag) -> {}, Logging.Severity.LS_NONE)
                .createInitializationOptions());
        initialized = true;
    }

    @Override public void start(String token) {
        if (closed.get()) return;
        listener.onStatus(1, "Đang kết nối Ultra Live…");
        timer.postDelayed(timeout, 35_000);
        try {
            initialize(app);
            // Load the native signal meter on the worker, never on a media callback.
            if (voice) Engine.pcmLevel(new byte[0]);
            if (closed.get()) return;
            factory = PeerConnectionFactory.builder().setAudioDeviceModule(audio.create())
                    .createPeerConnectionFactory();
            if (closed.get()) return;
            PeerConnection.RTCConfiguration config =
                    new PeerConnection.RTCConfiguration(Collections.emptyList());
            config.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;
            config.audioJitterBufferFastAccelerate = true;
            peer = factory.createPeerConnection(config, this);
            if (peer == null) throw new IllegalStateException();
            // WebRTC's remote audio track feeds its own AudioDeviceModule. No
            // transcript filter, PCM queue, silence injection, or TTS here.
            peer.setAudioPlayout(voice);
            source = factory.createAudioSource(new MediaConstraints());
            microphone = factory.createAudioTrack("rpa-mic", source);
            peer.addTrack(microphone, Collections.singletonList("rpa-audio"));
            events = peer.createDataChannel("oai-events", new DataChannel.Init());
            if (events == null) throw new IllegalStateException();
            events.registerObserver(this);
            if (closed.get()) return;
            SessionDescription offer = step(s -> peer.createOffer(s, new MediaConstraints()));
            if (offer == null) throw new IllegalStateException();
            step(s -> peer.setLocalDescription(s, offer));
            if (closed.get()) return;
            // OpenAI uses a single SDP exchange, without trickling local candidates.
            String answer = signaling.exchange(token, offer.description);
            if (closed.get()) return;
            SessionDescription remote = new SessionDescription(SessionDescription.Type.ANSWER, answer);
            step(s -> peer.setRemoteDescription(s, remote));
        } catch (RtcSignaling.Failure e) {
            fail(e.getMessage());
        } catch (IOException e) {
            // Bootstrap and RtcAudio supply only fixed messages. Other
            // network exceptions and native SDP error strings are never shown.
            fail(factory == null && e.getMessage() != null ? e.getMessage() : CONNECTION);
        } catch (LinkageError | RuntimeException e) {
            fail(CONNECTION);
        }
    }

    static final class Step implements SdpObserver {
        final CountDownLatch done = new CountDownLatch(1);
        private SessionDescription description;
        private boolean success;
        @Override public void onCreateSuccess(SessionDescription sdp) {
            description = sdp;
            onSetSuccess();
        }
        @Override public void onSetSuccess() {
            success = true;
            done.countDown();
        }
        @Override public void onCreateFailure(String reason) { done.countDown(); }
        @Override public void onSetFailure(String reason) { done.countDown(); }
        SessionDescription result() throws IOException {
            try {
                if (done.await(6, TimeUnit.SECONDS) && success) return description;
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            throw new IOException(CONNECTION);
        }
    }

    private SessionDescription step(Consumer<Step> submit) throws IOException {
        Step step = new Step();
        pending = step;
        try {
            if (closed.get()) throw new IOException(CONNECTION);
            submit.accept(step);
            return step.result();
        } finally {
            pending = null;
        }
    }

    private void onWorker(Runnable task) {
        if (closed.get()) return;
        try {
            worker.execute(() -> {
                if (!closed.get()) task.run();
            });
        } catch (RejectedExecutionException ignored) {
            // The activity has stopped.
        }
    }

    @Override public void onConnectionChange(PeerConnection.PeerConnectionState state) {
        switch (state) {
            case CONNECTED -> onWorker(() -> {
                if (connected) return;
                connected = true;
                timer.removeCallbacks(timeout);
                listener.onStatus(1, voice ? "Đang kiểm tra micrô và tai nghe…" : "Đang kiểm tra micrô…");
                audio.connected();
                pollStats();
            });
            case FAILED, CLOSED, DISCONNECTED -> fail(INTERRUPTED);
            default -> { }
        }
    }

    private void pollStats() {
        if (closed.get()) return;
        try {
            peer.getStats(report -> onWorker(() -> display.accept(metrics.report(report))));
        } catch (RuntimeException ignored) {
            // A missing stats report must not interrupt translation.
        }
        timer.postDelayed(() -> onWorker(this::pollStats), 1000);
    }

    @Override public void onMessage(DataChannel.Buffer message) {
        if (closed.get() || message.binary || message.data.remaining() > 128 * 1024) return;
        // The native buffer ceases to be valid as soon as this callback returns.
        ByteBuffer data = message.data.slice();
        byte[] bytes = new byte[data.remaining()];
        data.get(bytes);
        onWorker(() -> RtcEvents.accept(new String(bytes, StandardCharsets.UTF_8), listener));
    }

    @Override public void onStateChange() {
        onWorker(() -> {
            if (events.state() == DataChannel.State.CLOSED) fail(INTERRUPTED);
        });
    }

    @Override public void onIceConnectionChange(PeerConnection.IceConnectionState state) {
        if (state == PeerConnection.IceConnectionState.FAILED) fail(CONNECTION);
    }
    @Override public void onBufferedAmountChange(long previousAmount) {}
    @Override public void onSignalingChange(PeerConnection.SignalingState state) {}
    @Override public void onIceConnectionReceivingChange(boolean receiving) {}
    @Override public void onIceGatheringChange(PeerConnection.IceGatheringState state) {}
    @Override public void onIceCandidate(IceCandidate candidate) {}
    @Override public void onIceCandidatesRemoved(IceCandidate[] candidates) {}
    @Override public void onAddStream(MediaStream stream) {}
    @Override public void onRemoveStream(MediaStream stream) {}
    @Override public void onDataChannel(DataChannel channel) {}
    @Override public void onRenegotiationNeeded() {}

    private void fail(String message) {
        if (closed.get()) return;
        listener.onStatus(2, message);
    }

    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        timer.removeCallbacksAndMessages(null);
        audio.mute();
        signaling.cancel();
        Step step = pending;
        if (step != null) step.done.countDown();
        worker.execute(this::dispose);
    }

    private static void release(Runnable release) {
        try { release.run(); } catch (RuntimeException | LinkageError ignored) { }
    }

    // Never dispose inside a libwebrtc callback or on the UI thread.
    private void dispose() {
        if (events != null) {
            release(events::unregisterObserver);
            release(events::close);
            release(events::dispose);
        }
        if (peer != null) release(peer::dispose);
        if (microphone != null) release(microphone::dispose);
        if (source != null) release(source::dispose);
        if (factory != null) release(factory::dispose);
        release(audio::close);
    }
}
