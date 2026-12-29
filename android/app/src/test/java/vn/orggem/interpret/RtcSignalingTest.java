package vn.orggem.interpret;

import static org.junit.Assert.*;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.cert.Certificate;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.HttpsURLConnection;

public class RtcSignalingTest {
    private static final String TOKEN = "ek_test_only";
    private static final String OFFER = "v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\na=sendrecv\r\n";
    private static final String ANSWER = "v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\na=setup:active\r\n";

    private static class Transport extends HttpsURLConnection {
        final ByteArrayOutputStream sent = new ByteArrayOutputStream();
        final CountDownLatch disconnected = new CountDownLatch(1);
        int status = 201;
        String response = ANSWER;
        boolean opened;

        Transport() throws IOException { super(new URL("https://unused.invalid/")); }
        @Override public void connect() { fail("No network in tests"); }
        @Override public void disconnect() { disconnected.countDown(); }
        @Override public boolean usingProxy() { return false; }
        @Override public String getCipherSuite() { return ""; }
        @Override public Certificate[] getLocalCertificates() { return null; }
        @Override public Certificate[] getServerCertificates() { return null; }
        @Override public OutputStream getOutputStream() { return sent; }
        @Override public int getResponseCode() throws IOException { return status; }
        @Override public InputStream getInputStream() {
            assertTrue(status >= 200 && status < 300);
            return new ByteArrayInputStream(response.getBytes(StandardCharsets.UTF_8));
        }
    }

    private RtcSignaling signaling(Transport transport) {
        return new RtcSignaling() {
            @Override HttpsURLConnection open(URL url) {
                assertEquals("https://api.openai.com/v1/realtime/translations/calls", url.toString());
                transport.opened = true;
                return transport;
            }
        };
    }

    @Test public void postsOfferAsSdpAndPreservesAnswerLineEndings() throws Exception {
        Transport http = new Transport();
        assertEquals(ANSWER, signaling(http).exchange(TOKEN, OFFER));
        assertEquals("POST", http.getRequestMethod());
        assertFalse(http.getInstanceFollowRedirects());
        assertFalse(http.getUseCaches());
        assertTrue(http.getReadTimeout() > 0 && http.getConnectTimeout() > 0);
        assertEquals("Bearer " + TOKEN, http.getRequestProperty("Authorization"));
        assertEquals("application/sdp", http.getRequestProperty("Content-Type"));
        assertEquals(OFFER, http.sent.toString("UTF-8"));
        assertEquals(0L, http.disconnected.getCount());
    }

    @Test public void rejectsApiKeysBadOffersAndCancelledCallsLocally() throws Exception {
        Transport http = new Transport();
        RtcSignaling rtc = signaling(http);
        for (String bad : new String[]{null, "sk-test-only", TOKEN + "\r\nInjected: 1"}) {
            assertThrows(RtcSignaling.Failure.class, () -> rtc.exchange(bad, OFFER));
        }
        assertThrows(RtcSignaling.Failure.class, () -> rtc.exchange(TOKEN, "v=0\r\n"));
        rtc.cancel();
        assertThrows(RtcSignaling.Failure.class, () -> rtc.exchange(TOKEN, OFFER));
        assertFalse(http.opened);
    }

    @Test public void rejectsRedirectsErrorsAndInvalidAnswersWithoutDisclosure() throws Exception {
        for (int status : new int[]{200, 301, 307, 401, 403, 429, 503}) {
            Transport http = new Transport();
            http.status = status;
            http.response = TOKEN + OFFER;
            RtcSignaling.Failure error = assertThrows(RtcSignaling.Failure.class,
                    () -> signaling(http).exchange(TOKEN, OFFER));
            assertFalse(error.getMessage().contains(TOKEN));
            assertFalse(error.getMessage().contains(OFFER));
            assertEquals(0L, http.disconnected.getCount());
        }
        Transport huge = new Transport();
        huge.response = ANSWER + "x".repeat(128 * 1024);
        assertThrows(RtcSignaling.Failure.class, () -> signaling(huge).exchange(TOKEN, OFFER));
        Transport broken = new Transport() {
            @Override public int getResponseCode() throws IOException { throw new IOException(TOKEN); }
        };
        RtcSignaling.Failure error = assertThrows(RtcSignaling.Failure.class,
                () -> signaling(broken).exchange(TOKEN, OFFER));
        assertFalse(error.getMessage().contains(TOKEN));
        assertNull(error.getCause());
    }

    @Test public void cancellationDisconnectsAndDiscardsLateSuccess() throws Exception {
        CountDownLatch waiting = new CountDownLatch(1);
        Transport http = new Transport() {
            @Override public int getResponseCode() {
                waiting.countDown();
                try {
                    assertTrue(disconnected.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
                return 200;
            }
        };
        RtcSignaling rtc = signaling(http);
        FutureTask<RtcSignaling.Failure> request = new FutureTask<>(
                () -> assertThrows(RtcSignaling.Failure.class, () -> rtc.exchange(TOKEN, OFFER)));
        new Thread(request).start();
        assertTrue(waiting.await(5, TimeUnit.SECONDS));
        rtc.cancel();
        assertTrue(request.get(5, TimeUnit.SECONDS).getMessage().contains("hủy"));
    }
}
