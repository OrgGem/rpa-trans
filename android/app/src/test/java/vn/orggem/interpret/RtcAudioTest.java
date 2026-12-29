package vn.orggem.interpret;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.media.AudioDeviceInfo;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.os.Looper;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** Offline checks. No native WebRTC initialization, recording or network requests. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
@LooperMode(LooperMode.Mode.PAUSED)
public class RtcAudioTest {
    @Test public void pinnedSdkExposesBothAndroidDevices() throws Exception {
        assertEquals(AudioTrack.class, RtcAudio.routeField(true).getType());
        assertEquals(AudioRecord.class, RtcAudio.routeField(false).getType());
    }

    @Test public void rejectsSpeakerUnverifiedRouteAndDifferentHeadset() {
        int a2dp = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP;
        assertTrue(RtcAudio.headset(a2dp, true, 12, -1));
        assertTrue(RtcAudio.headset(AudioDeviceInfo.TYPE_BLE_HEADSET, true, 12, 12));
        assertFalse(RtcAudio.headset(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, true, 12, -1));
        assertFalse(RtcAudio.headset(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, true, 12, -1));
        assertFalse(RtcAudio.headset(a2dp, false, 12, -1));
        assertFalse(RtcAudio.headset(a2dp, true, 0, -1));
        assertFalse(RtcAudio.headset(a2dp, true, 13, 12));
    }

    private final List<String> errors = new ArrayList<>();
    private RtcAudio audio() {
        return new RtcAudio(RuntimeEnvironment.getApplication(), true, new Engine.Listener() {
            @Override public void onStatus(int code, String message) {
                assertEquals(2, code);
                errors.add(message);
            }
            @Override public void onText(int speaker, boolean original, String delta) { fail(); }
            @Override public void onVoice(byte[] pcm) { fail(); }
        }, null);
    }

    @Test public void readinessRequiresMediaAndStopsAfterTimeout() {
        try (RtcAudio audio = audio()) {
            audio.connected();
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1));
            assertTrue(errors.isEmpty());
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3));
            assertEquals(1, errors.size());
            assertTrue(errors.get(0).contains("micrô"));
        }
    }

    @Test public void terminalMuteRejectsDelayedEventsAndErrorsAreSanitized() {
        try (RtcAudio audio = audio()) {
            audio.connected();
            audio.mute();
            audio.connected();
            audio.onWebRtcAudioTrackError("late");
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4));
            assertTrue(errors.isEmpty());
        }
        try (RtcAudio audio = audio()) {
            audio.onWebRtcAudioTrackError("private driver detail");
            audio.onWebRtcAudioRecordError("duplicate");
            assertEquals(1, errors.size());
            assertFalse(errors.get(0).contains("private driver detail"));
        }
    }
}
