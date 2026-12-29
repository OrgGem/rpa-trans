package vn.orggem.interpret;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;

import javax.net.ssl.HttpsURLConnection;

/** One call, one SDP offer. The translation configuration is bound to the ephemeral token. */
class RtcSignaling {
    private static final String ENDPOINT =
            "https://api.openai.com/v1/realtime/translations/calls";
    private static final int MAX_SDP = 128 * 1024;
    private static final String INVALID = "Phản hồi WebRTC không hợp lệ. Hãy thử lại.";
    private volatile HttpsURLConnection active;
    private volatile boolean cancelled;

    static final class Failure extends IOException {
        Failure(String message) { super(message); }
    }

    HttpsURLConnection open(URL endpoint) throws IOException {
        return (HttpsURLConnection) endpoint.openConnection();
    }

    String exchange(String token, String offer) throws IOException {
        ensureActive();
        if (!TranslationToken.validToken(token)) {
            throw new Failure("Mã phiên Ultra Live không hợp lệ. Hãy bắt đầu lại.");
        }
        if (!audioSdp(offer)) throw new Failure("Không tạo được đề nghị kết nối âm thanh WebRTC.");
        byte[] body = offer.getBytes(StandardCharsets.UTF_8);
        if (body.length > MAX_SDP) throw new Failure("Dữ liệu kết nối WebRTC quá lớn.");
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
                connection.setRequestProperty("Authorization", "Bearer " + token);
                connection.setRequestProperty("Content-Type", "application/sdp");
                active = connection;
                ensureActive();
                try (OutputStream out = connection.getOutputStream()) {
                    ensureActive();
                    out.write(body);
                }
                ensureActive();
                int status = connection.getResponseCode();
                ensureActive();
                if (status < 200 || status >= 300) throw httpFailure(status);
                String answer;
                try (InputStream in = connection.getInputStream()) {
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                    byte[] part = new byte[4096];
                    int n;
                    while ((n = in.read(part)) != -1) {
                        ensureActive();
                        if (n > MAX_SDP - bytes.size()) throw new Failure(INVALID);
                        bytes.write(part, 0, n);
                    }
                    answer = new String(bytes.toByteArray(), StandardCharsets.UTF_8);
                }
                ensureActive();
                if (!audioSdp(answer)) throw new Failure(INVALID);
                return answer;
            } finally {
                active = null;
                connection.disconnect();
            }
        } catch (Failure e) {
            // Drop suppressed transport exceptions. Never expose SDP, tokens or error bodies.
            throw new Failure(e.getMessage());
        } catch (IOException | RuntimeException e) {
            ensureActive();
            throw new Failure("Không kết nối được Ultra Live. Hãy kiểm tra mạng hoặc chọn Dịch nhanh.");
        }
    }

    private static boolean audioSdp(String sdp) {
        return sdp != null && sdp.length() <= MAX_SDP
                && (sdp.startsWith("v=0\r\n") || sdp.startsWith("v=0\n"))
                && sdp.contains("\nm=audio ") && sdp.indexOf(0) == -1;
    }

    private static Failure httpFailure(int code) {
        return new Failure(switch (code) {
            case 401 -> "Mã phiên Ultra Live đã hết hạn hoặc không hợp lệ. Hãy bắt đầu lại.";
            case 403 -> "Hãy kiểm tra quyền dùng Realtime Translation của dự án OpenAI.";
            case 429 -> "OpenAI giới hạn yêu cầu. Hãy kiểm tra số dư và số phiên đang mở.";
            default -> "Không mở được Ultra Live (HTTP " + code + "). Hãy thử lại hoặc chọn Dịch nhanh.";
        });
    }

    private void ensureActive() throws Failure {
        if (cancelled) throw new Failure("Đã hủy kết nối Ultra Live.");
    }

    void cancel() {
        if (cancelled) return;
        cancelled = true;
        HttpsURLConnection connection = active;
        if (connection == null) return;
        // Closing an in-flight TLS stream may block. Never wait for it on the main thread.
        new Thread(() -> {
            try {
                connection.disconnect();
            } catch (RuntimeException ignored) {
                // exchange() also disconnects on every exit.
            }
        }, "rpa-cancel-sdp").start();
    }
}
