package vn.orggem.interpret;

import android.content.Context;
import android.content.res.AssetManager;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.GeneralSecurityException;
import java.util.concurrent.Executor;

/** The main thread controls lifetime. Each callback captures this particular session. */
final class Session implements AutoCloseable, Engine.Listener, PhoneAudio.Listener {
    interface Ui {
        void status(int code, String message);
        void transcript(int speaker, boolean original, String delta);
        default void metrics(String details) {}
    }

    interface LiveCall extends AutoCloseable {
        void start(String token);
        @Override void close();
    }

    static final int ULTRA = 3;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Context app;
    private final Executor worker;
    private final Ui ui;
    private final PhoneAudio audio;
    private final ApiKeyVault vault;
    private final TranslationToken exchange;
    private volatile boolean closed;
    private boolean audioRequested;
    private boolean audioReady;
    private String pendingReady;
    private Engine engine;
    private LiveCall live;
    private long id;

    Session(Context context, Executor worker, Ui ui, boolean voice) {
        this(context, worker, ui, voice, new ApiKeyVault(context), new TranslationToken(context));
    }

    Session(Context context, Executor worker, Ui ui, boolean voice,
            ApiKeyVault vault, TranslationToken exchange) {
        this.app = context.getApplicationContext();
        this.worker = worker;
        this.ui = ui;
        this.audio = new PhoneAudio(app, voice, this);
        this.vault = vault;
        this.exchange = exchange;
    }

    // All start/stop work is serialized, even if Rust signals readiness before start returns.
    void begin(String credential, int source, int mode, boolean voice) {
        if (closed) return;
        if (BuildConfig.API_ONLY && mode != 0 && mode != ULTRA) {
            onStatus(2, "Bản API chỉ hỗ trợ Ultra Live và Dịch nhanh.");
            return;
        }
        if (mode == ULTRA) {
            beginLive(credential, new RtcCall(app, voice, worker, this, this::onMetrics));
            return;
        }
        worker.execute(() -> {
            if (closed) return;
            try {
                String directory = BuildConfig.API_ONLY ? "" : prepareModels(mode);
                if (closed) return;
                String token = tokenForStart(credential);
                if (closed || token == null) return;
                engine = new Engine(this);
                id = engine.start(token, source, mode, voice, directory);
                if (id <= 0) onStatus(2, "Không thể mở phiên dịch. Hãy thử lại.");
            } catch (IOException ex) {
                onStatus(2, "Không thể chuẩn bị mô hình giọng nói. Hãy kiểm tra bộ nhớ trống.");
            } catch (LinkageError | RuntimeException ex) {
                onStatus(2, "Không tải được bộ dịch. Hãy kiểm tra bản cài đặt.");
            }
        });
    }

    // Publish the cancellable call before waiting for credentials. Ultra uses
    // the native WebRTC audio path, never the older PhoneAudio PCM queue.
    void beginLive(String credential, LiveCall call) {
        live = call;
        worker.execute(() -> {
            String token = tokenForStart(credential);
            if (!closed && token != null) call.start(token);
        });
    }

    private void onMetrics(String details) {
        if (closed) return;
        main.post(() -> {
            if (!closed) ui.metrics(details);
        });
    }

    // Null explicitly selects the saved key. A pasted ek_ never reads or replaces it.
    // This runs on the session worker before JNI or microphone capture.
    String tokenForStart(String credential) {
        if (closed) return null;
        if (TranslationToken.validToken(credential)) return credential;
        onStatus(1, "Đang lấy mã phiên từ OpenAI…");
        String key;
        try {
            key = credential == null ? vault.read() : credential;
        } catch (IOException | GeneralSecurityException | RuntimeException e) {
            onStatus(2, "Không đọc được khóa đã lưu. Hãy xóa khóa trên máy rồi nhập lại.");
            return null;
        }
        if (closed) return null;
        String token;
        try {
            token = exchange.mint(key);
        } catch (TranslationToken.Failure e) {
            onStatus(2, e.getMessage());
            return null;
        } catch (IOException | RuntimeException e) {
            onStatus(2, "Không lấy được mã phiên. Hãy kiểm tra kết nối và thử lại.");
            return null;
        }
        if (closed) return null;
        if (!TranslationToken.validToken(token)) {
            onStatus(2, "OpenAI không trả về mã phiên hợp lệ.");
            return null;
        }
        if (credential != null) {
            try {
                vault.save(key);
            } catch (IOException | GeneralSecurityException | RuntimeException e) {
                onStatus(2, "Không lưu được khóa bằng Android Keystore. Hãy thử lại hoặc dùng mã ek_ tạm thời.");
                return null;
            }
        }
        return closed ? null : token;
    }

    // Compressed assets cannot be opened with openFd(). Only expand the files
    // needed for this mode. Bump the cache version if the pinned models change.
    String prepareModels(int mode) throws IOException {
        if (BuildConfig.API_ONLY) throw new IOException("Local models unavailable");
        File directory = new File(app.getNoBackupFilesDir(), "models-v1");
        if (mode == 0 || mode == ULTRA) return directory.getAbsolutePath();
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException();
        String[] files = mode == 1 ? new String[]{"camp.onnx"}
                : new String[]{"enroll.onnx", "chunk_int8.onnx"};
        for (String name : files) {
            if (closed) break;
            File dest = new File(directory, name);
            long size = switch (name) {
                case "camp.onnx" -> 28_281_165L;
                case "enroll.onnx" -> 12_476_014L;
                case "chunk_int8.onnx" -> 66_608_910L;
                default -> throw new IOException("Unknown model");
            };
            if (dest.isFile() && dest.length() == size) continue;
            File tmp = File.createTempFile(name, ".tmp", directory);
            try {
                try (InputStream in = app.getAssets().open(name, AssetManager.ACCESS_STREAMING);
                     FileOutputStream out = new FileOutputStream(tmp)) {
                    byte[] buffer = new byte[128 * 1024];
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        if (closed) break;
                        out.write(buffer, 0, read);
                    }
                }
                if (closed) break;
                if (tmp.length() != size || !tmp.renameTo(dest)) throw new IOException();
            } finally {
                if (tmp.exists()) tmp.delete();
            }
        }
        return directory.getAbsolutePath();
    }

    @Override public void onStatus(int code, String message) {
        if (closed) return;
        main.post(() -> {
            if (closed) return;
            if (code == 0 && !audioRequested) {
                audioRequested = true;
                worker.execute(() -> {
                    if (closed || id <= 0) return;
                    try {
                        audio.start();
                    } catch (Exception ex) {
                        onAudioError(ex.getMessage());
                    }
                });
            }
            // The Rust engine can connect before Android has finished routing.
            // Ultra Live verifies its own devices before emitting status 3.
            if (code == 3 && audioRequested && !audioReady) {
                pendingReady = message == null ? "" : message;
                return;
            }
            ui.status(code, message);
        });
    }

    @Override public void onAudioReady() {
        main.post(() -> {
            if (closed) return;
            audioReady = true;
            if (pendingReady != null) {
                ui.status(3, pendingReady);
                pendingReady = null;
            }
        });
    }

    @Override public void onText(int speaker, boolean original, String delta) {
        if (closed || delta == null || delta.isEmpty()) return;
        main.post(() -> {
            if (!closed) ui.transcript(speaker, original, delta);
        });
    }

    @Override public void onVoice(byte[] pcm) {
        if (!closed) audio.play(pcm);
    }

    @Override public void onAudioError(String message) {
        onStatus(2, message == null ? "Lỗi âm thanh." : message);
    }

    @Override public synchronized void onInput(byte[] frame) {
        if (!closed && id > 0 && !engine.push(id, frame)) {
            onStatus(2, "Đường truyền quá chậm. Hãy kiểm tra mạng và mở lại phiên.");
        }
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        exchange.cancel();
        if (live != null) live.close();
        audio.close();
        main.removeCallbacksAndMessages(null);
        worker.execute(() -> {
            synchronized (this) {
                if (id > 0) engine.stop(id);
                id = 0;
            }
        });
    }
}
