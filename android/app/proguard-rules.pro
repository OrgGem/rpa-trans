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
