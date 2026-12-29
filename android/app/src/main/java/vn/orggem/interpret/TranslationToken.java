package vn.orggem.interpret;

import android.content.Context;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;

import javax.net.ssl.HttpsURLConnection;

/** One session's exchange. Only the short-lived value is passed on to Rust. */
class TranslationToken {
    private static final String ENDPOINT =
            "https://api.openai.com/v1/realtime/translations/client_secrets";
    private static final String INVALID =
            "OpenAI không trả về mã phiên hợp lệ. Hãy thử lại.";
    private final Context app;
    private volatile boolean cancelled;
    private volatile HttpsURLConnection active;

    static final class Failure extends IOException {
        Failure(String message) { super(message); }
    }

    TranslationToken(Context context) {
        app = context.getApplicationContext();
    }

    // The production endpoint is fixed. Tests override only the transport.
    HttpsURLConnection open(URL endpoint) throws IOException {
        return (HttpsURLConnection) endpoint.openConnection();
    }

    static boolean validApiKey(String value) {
        return value != null && value.matches("sk-[A-Za-z0-9._-]{5,4093}");
    }

    static boolean validToken(String value) {
        return value != null && value.matches("ek_[!-~]{5,4093}");
    }

    String mint(String apiKey) throws IOException {
        ensureActive();
        if (!validApiKey(apiKey)) {
            throw new Failure("Hãy nhập lại API key OpenAI bắt đầu bằng sk-.");
        }
        byte[] body;
        try (InputStream in = app.getAssets().open("session.json")) {
            body = readBounded(in);
        } catch (IOException e) {
            throw new Failure("Không đọc được cấu hình dịch. Hãy cài lại ứng dụng.");
        }
        ensureActive();
        try {
            HttpsURLConnection connection = open(new URL(ENDPOINT));
            try {
                connection.setInstanceFollowRedirects(false);
                connection.setUseCaches(false);
                connection.setConnectTimeout(10_000);
                connection.setReadTimeout(15_000);
                connection.setRequestMethod("POST");
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(body.length);
                connection.setRequestProperty("Content-Type", "application/json");
                connection.setRequestProperty("Authorization", "Bearer " + apiKey);
                active = connection;
                ensureActive();
                try (OutputStream out = connection.getOutputStream()) {
                    ensureActive();
                    out.write(body);
                }
                ensureActive();
                int code = connection.getResponseCode();
                ensureActive();
                if (code < 200 || code >= 300) throw httpFailure(code);
                byte[] reply;
                try (InputStream in = connection.getInputStream()) {
                    reply = readBounded(in);
                }
                Object value = new JSONObject(new String(reply, StandardCharsets.UTF_8)).opt("value");
                if (!(value instanceof String token) || !validToken(token)) {
                    throw new Failure(INVALID);
                }
                ensureActive();
                return token;
            } finally {
                active = null;
                connection.disconnect();
            }
        } catch (Failure e) {
            // Resource cleanup may attach an exception containing request details.
            throw new Failure(e.getMessage());
        } catch (JSONException e) {
            throw new Failure(INVALID);
        } catch (IOException | RuntimeException e) {
            ensureActive();
            throw new Failure("Không kết nối được với OpenAI. Hãy kiểm tra mạng và thử lại.");
        }
    }

    private static Failure httpFailure(int code) {
        // Never display the response body. An authentication error may echo a key.
        return new Failure(switch (code) {
            case 401 -> "OpenAI từ chối API key. Hãy kiểm tra hoặc thay khóa đã lưu.";
            case 403 -> "Hãy kiểm tra quyền dùng Realtime Translation của dự án OpenAI.";
            case 429 -> "OpenAI giới hạn yêu cầu. Hãy kiểm tra số dư API, hạn mức hoặc thử lại sau.";
            default -> "Không tạo được mã phiên OpenAI (HTTP " + code + "). Hãy thử lại sau.";
        });
    }

    private byte[] readBounded(InputStream in) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] chunk = new byte[4096];
        while (true) {
            ensureActive();
            int length = in.read(chunk);
            if (length < 0) return bytes.toByteArray();
            if (bytes.size() + length > 64 * 1024) throw new Failure(INVALID);
            bytes.write(chunk, 0, length);
        }
    }

    private void ensureActive() throws Failure {
        if (cancelled) throw new Failure("Đã hủy yêu cầu tạo mã phiên.");
    }

    void cancel() {
        if (cancelled) return;
        cancelled = true;
        HttpsURLConnection connection = active;
        if (connection != null) {
            // Closing a network socket can block. Never do this on the UI thread.
            new Thread(() -> {
                try {
                    connection.disconnect();
                } catch (RuntimeException ignored) {
                    // The worker also disconnects in its finally block.
                }
            }, "rpa-cancel-token").start();
        }
    }
}
