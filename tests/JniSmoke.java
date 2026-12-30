package vn.orggem.interpret;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Runs on the desktop JVM, with no Android or OpenAI dependency. */
public final class JniSmoke implements Engine.Listener {
    private final LinkedBlockingQueue<Integer> events = new LinkedBlockingQueue<>();
    private volatile String failure;

    @Override public void onStatus(int code, String message) {
        if (code == 2) failure = message;
        events.add(code);
    }
    @Override public void onText(int speaker, boolean original, String delta) {
        throw new AssertionError("unexpected caption");
    }
    @Override public void onVoice(byte[] pcm) {
        throw new AssertionError("unexpected audio");
    }

    private void await(int code) throws Exception {
        for (;;) {
            Integer value = events.poll(8, TimeUnit.SECONDS);
            if (value == null) throw new AssertionError("no callback");
            if (value == code) return;
            if (value != 1) throw new AssertionError("unexpected event " + value);
        }
    }

    public static void main(String[] args) throws Exception {
        if (Engine.pcmLevel(new byte[960]) != 0 || Engine.pcmLevel(new byte[]{0, -4}) != 1024
                || Engine.pcmLevel(new byte[4098]) != 0) throw new AssertionError("RTC levels");
        JniSmoke check = new JniSmoke();
        Engine engine = new Engine(check);
        if (engine.start("bad", 0, 0, false, "") != 0) throw new AssertionError();
        if (args.length == 1 && args[0].equals("api")) {
            // Reject model-dependent modes synchronously, before enrollment or any network I/O.
            for (int mode : new int[]{1, 2}) {
                if (engine.start("ek_fixture", 0, mode, true, "") != 0) {
                    throw new AssertionError("Unexpected group session in API-only build");
                }
            }
            if (!check.events.isEmpty()) throw new AssertionError("Unexpected callback");
            System.out.println("API-only JNI levels and group mode rejection passed");
            return;
        }
        long id = engine.start("ek_fixture", 0, 2, false, "");
        if (id <= 0) throw new AssertionError();
        check.await(0);
        byte[] packet = new byte[1920];
        if (engine.push(id, new byte[5])) throw new AssertionError();
        if (!engine.push(id, packet)) throw new AssertionError();
        engine.stop(id);
        if (engine.push(id, packet)) throw new AssertionError("stale session");

        JniSmoke next = new JniSmoke();
        Engine second = new Engine(next);
        long other = second.start("ek_fixture", 0, 2, false, "");
        if (other <= id) throw new AssertionError();
        next.await(0);
        engine.stop(id);
        // All-silence enrollment fails locally before any network connection.
        for (int i = 0; i < 3 * 7 * 25; i++) {
            if (!second.push(other, packet)) throw new AssertionError("rejected frame " + i);
            Thread.sleep(2);
        }
        next.await(2);
        if (!next.failure.contains("giây")) throw new AssertionError(next.failure);
        second.stop(other);
        System.out.println("JNI lifecycle and UTF-8 callbacks passed");
    }
}
