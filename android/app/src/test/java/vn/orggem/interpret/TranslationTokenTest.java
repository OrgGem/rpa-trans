package vn.orggem.interpret;

import static org.junit.Assert.*;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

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

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class TranslationTokenTest {
    private static final String KEY = "sk-proj-simulated";

    private static class Fake extends HttpsURLConnection {
        final ByteArrayOutputStream body = new ByteArrayOutputStream();
        final CountDownLatch disconnected = new CountDownLatch(1);
        boolean opened;
        int code = 200;
        String response = "{\"value\":\"ek_simulated\"}";

        Fake() throws IOException { super(new URL("https://unused.invalid/")); }
        @Override public void connect() { fail("No network in tests"); }
        @Override public void disconnect() { disconnected.countDown(); }
        @Override public boolean usingProxy() { return false; }
        @Override public String getCipherSuite() { return ""; }
        @Override public Certificate[] getLocalCertificates() { return null; }
        @Override public Certificate[] getServerCertificates() { return null; }
        @Override public OutputStream getOutputStream() { return body; }
        @Override public int getResponseCode() throws IOException { return code; }
        @Override public InputStream getInputStream() {
            assertEquals(200, code);
            return new ByteArrayInputStream(response.getBytes(StandardCharsets.UTF_8));
        }
    }

    private TranslationToken exchange(Fake fake) {
        return new TranslationToken(RuntimeEnvironment.getApplication()) {
            @Override HttpsURLConnection open(URL endpoint) {
                assertEquals("https://api.openai.com/v1/realtime/translations/client_secrets",
                        endpoint.toExternalForm());
                fake.opened = true;
                return fake;
            }
        };
    }

    @Test public void postsTranslationConfigAndReturnsOnlySessionValue() throws Exception {
        Fake fake = new Fake();
        assertEquals("ek_simulated", exchange(fake).mint(KEY));
        assertEquals("POST", fake.getRequestMethod());
        assertEquals("Bearer " + KEY, fake.getRequestProperty("Authorization"));
        assertEquals("application/json", fake.getRequestProperty("Content-Type"));
        assertFalse(fake.getInstanceFollowRedirects());
        assertFalse(fake.getUseCaches());
        assertTrue(fake.getConnectTimeout() > 0 && fake.getReadTimeout() > 0);
        String body = fake.body.toString("UTF-8");
        assertFalse(body.contains(KEY));
        JSONObject config = new JSONObject(body);
        assertEquals(600, config.getJSONObject("expires_after").getInt("seconds"));
        JSONObject session = config.getJSONObject("session");
        assertEquals("gpt-realtime-translate", session.getString("model"));
        assertEquals("vi", session.getJSONObject("audio").getJSONObject("output").getString("language"));
        assertEquals(0, fake.disconnected.getCount());
    }

    @Test public void rejectsInvalidInputAndEarlyCancellationBeforeOpening() throws Exception {
        Fake fake = new Fake();
        TranslationToken client = exchange(fake);
        for (String key : new String[]{"ek_simulated", KEY + "\r\nX-Header: value", "", null}) {
            assertThrows(TranslationToken.Failure.class, () -> client.mint(key));
        }
        client.cancel();
        assertThrows(TranslationToken.Failure.class, () -> client.mint(KEY));
        assertFalse(fake.opened);
    }

    @Test public void ignoresErrorBodiesAndRedactsTransportExceptions() throws Exception {
        for (int code : new int[]{307, 401, 403, 429, 500}) {
            Fake fake = new Fake();
            fake.code = code;
            fake.response = KEY;
            TranslationToken.Failure error = assertThrows(TranslationToken.Failure.class,
                    () -> exchange(fake).mint(KEY));
            assertFalse(error.getMessage().contains(KEY));
            assertEquals(0, fake.disconnected.getCount());
        }
        Fake fake = new Fake() {
            @Override public int getResponseCode() throws IOException { throw new IOException(KEY); }
        };
        TranslationToken.Failure error = assertThrows(TranslationToken.Failure.class,
                () -> exchange(fake).mint(KEY));
        assertNull(error.getCause());
        assertFalse(error.getMessage().contains(KEY));
    }

    @Test public void rejectsMalformedAndOversizedResponses() throws Exception {
        for (String body : new String[]{KEY, "{}", "{\"value\":\"" + KEY + "\"}",
                "{\"value\":\"ek_bad token\"}", " ".repeat(65536) + "{\"value\":\"ek_tooBig\"}"}) {
            Fake fake = new Fake();
            fake.response = body;
            TranslationToken.Failure error = assertThrows(TranslationToken.Failure.class,
                    () -> exchange(fake).mint(KEY));
            assertFalse(error.getMessage().contains(KEY));
            assertEquals(0, fake.disconnected.getCount());
        }
    }

    @Test public void cancellingDisconnectsAndDiscardsLateSuccess() throws Exception {
        CountDownLatch waiting = new CountDownLatch(1);
        Fake fake = new Fake() {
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
        TranslationToken client = exchange(fake);
        FutureTask<TranslationToken.Failure> request = new FutureTask<>(
                () -> assertThrows(TranslationToken.Failure.class, () -> client.mint(KEY)));
        new Thread(request).start();
        assertTrue(waiting.await(5, TimeUnit.SECONDS));
        client.cancel();
        assertTrue(request.get(5, TimeUnit.SECONDS).getMessage().contains("hủy"));
    }
}
