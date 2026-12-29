# Rust exports Java_vn_orggem_interpret_Engine_* and calls these three methods
# by exact name and descriptor. R8 cannot infer these callbacks from Java code.
-keep class vn.orggem.interpret.Engine {
    native <methods>;
    void onStatus(int,java.lang.String);
    void onText(int,boolean,java.lang.String);
    void onVoice(byte[]);
}

# libjingle uses runtime JNI registration. RtcAudio also verifies the devices
# of the SDK's private AudioRecord and AudioTrack before enabling the route.
-keep class org.webrtc.** { *; }

# WebRTC 150 calls this bootstrap from JNI_OnLoad by name, before the first
# PeerConnection exists. It lives outside org.webrtc and has no Java callers.
-keep class org.jni_zero.JniZero {
    private static java.lang.Object[] init();
}
