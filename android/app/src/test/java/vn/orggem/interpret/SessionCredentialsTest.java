package vn.orggem.interpret;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.os.Looper;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.IOException;
import java.security.GeneralSecurityException;

/** Tests the boundary before the JNI engine starts. No real credentials or sockets. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class SessionCredentialsTest implements Session.Ui {
    private static final String NEW_KEY = "sk-proj-new-fixture";
    private String stored, lastKey, error;
    private int reads, writes, exchanges;
    private boolean reject, lock, stopDuringRequest;
    private Context app;
    private Session session;

    @Before public void setUp() {
        app = RuntimeEnvironment.getApplication();
        session = start();
    }

    private Session start() {
        ApiKeyVault vault = new ApiKeyVault(app) {
            @Override String read() throws GeneralSecurityException {
                reads++;
                if (lock) throw new GeneralSecurityException(NEW_KEY);
                return stored;
            }
            @Override void save(String key) throws IOException {
                writes++;
                if (lock) throw new IOException(NEW_KEY);
                stored = key;
            }
        };
        TranslationToken api = new TranslationToken(app) {
            @Override String mint(String key) throws IOException {
                lastKey = key;
                exchanges++;
                if (reject) throw new Failure("OpenAI từ chối API key.");
                if (stopDuringRequest) session.close();
                return "ek_fixture" + exchanges;
            }
        };
        return new Session(app, Runnable::run, this, false, vault, api);
    }

    @Override public void status(int code, String message) {
        if (code == 2) error = message;
    }
    @Override public void transcript(int speaker, boolean original, String delta) {
        fail("No translation should start");
    }

    @Test public void enteringOnceYieldsANewTokenEachTimeAndWritesOnlyOnce() {
        assertEquals("ek_fixture1", session.tokenForStart(NEW_KEY));
        assertEquals(NEW_KEY, stored);
        session.close();
        try (Session next = start()) {
            assertEquals("ek_fixture2", next.tokenForStart(null));
        }
        assertEquals(NEW_KEY, lastKey);
        assertEquals(1, reads);
        assertEquals(1, writes);
        assertEquals(2, exchanges);
    }

    @Test public void temporaryTokenBypassesStoredKey() {
        stored = NEW_KEY;
        assertEquals("ek_manual", session.tokenForStart("ek_manual"));
        assertEquals(0, reads + writes + exchanges);
        assertEquals(NEW_KEY, stored);
    }

    private static final class FakeCall implements Session.LiveCall {
        String token;
        int stops;
        @Override public void start(String token) { this.token = token; }
        @Override public void close() { stops++; }
    }

    @Test public void ultraUsesOnlyTheShortLivedTokenAndStopsOnce() {
        FakeCall live = new FakeCall();
        session.beginLive(NEW_KEY, live);
        assertEquals("ek_fixture1", live.token);
        assertEquals(NEW_KEY, stored);
        session.close();
        session.close();
        assertEquals(1, live.stops);
        try (Session next = start()) {
            FakeCall second = new FakeCall();
            next.beginLive(null, second);
            assertEquals("ek_fixture2", second.token);
        }
    }

    @Test public void ultraStopDuringExchangeCannotStartMediaAfterwards() {
        stopDuringRequest = true;
        FakeCall live = new FakeCall();
        session.beginLive(NEW_KEY, live);
        assertNull(live.token);
        assertEquals(1, live.stops);
        assertEquals(0, writes);
    }

    @Test public void badReplacementCannotOverwriteExistingKey() {
        stored = "sk-proj-old-fixture";
        if (BuildConfig.API_ONLY) {
            for (int mode : new int[]{1, 2}) {
                session.begin(NEW_KEY, 0, mode, false);
                shadowOf(Looper.getMainLooper()).idle();
                assertTrue(error.contains("Bản API"));
                assertEquals(0, reads + writes + exchanges);
                error = null;
            }
        }
        reject = true;
        session.begin(NEW_KEY, 0, 0, false);
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals("OpenAI từ chối API key.", error);
        assertEquals("sk-proj-old-fixture", stored);
        assertEquals(0, writes);
    }

    @Test public void cancellationDiscardsLateTokenAndDoesNotSave() {
        stopDuringRequest = true;
        assertNull(session.tokenForStart(NEW_KEY));
        assertEquals(0, writes);
        assertNull(session.tokenForStart(null));
        assertEquals(0, reads);
        assertEquals(1, exchanges);
    }

    @Test public void keystoreFailureCannotLeakAKeyOrUseAPlaintextFallback() {
        lock = true;
        assertNull(session.tokenForStart(null));
        assertEquals(0, exchanges);
        shadowOf(Looper.getMainLooper()).idle();
        assertFalse(error.contains(NEW_KEY));
        assertNull(session.tokenForStart(NEW_KEY));
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(error.contains("Android Keystore"));
        assertFalse(error.contains(NEW_KEY));
        assertNull(stored);
    }
}
