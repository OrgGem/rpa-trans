package vn.orggem.interpret;

/** One JNI callback target per session. This class and its methods must not be obfuscated. */
final class Engine {
    static {
        System.loadLibrary("interpreter");
    }

    interface Listener {
        void onStatus(int code, String message);
        void onText(int speaker, boolean original, String delta);
        void onVoice(byte[] pcm);
    }

    private final Listener listener;

    Engine(Listener listener) {
        this.listener = listener;
    }

    native long start(String token, int source, int mode, boolean voice, String modelDir);
    native boolean push(long id, byte[] frame);
    native void stop(long id);
    static native int pcmLevel(byte[] frame);

    void onStatus(int code, String message) { listener.onStatus(code, message); }
    void onText(int speaker, boolean original, String delta) {
        listener.onText(speaker, original, delta);
    }
    void onVoice(byte[] pcm) { listener.onVoice(pcm); }
}
