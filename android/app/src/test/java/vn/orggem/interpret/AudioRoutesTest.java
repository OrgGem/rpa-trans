package vn.orggem.interpret;

import static android.media.AudioDeviceInfo.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static vn.orggem.interpret.AudioDevices.device;

import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.AudioRouting;
import android.os.Handler;
import android.os.Looper;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;

import java.util.ArrayList;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
@LooperMode(LooperMode.Mode.PAUSED)
public class AudioRoutesTest {
    private final AudioDeviceInfo speaker = device(TYPE_BUILTIN_SPEAKER, 11, true);
    private final AudioDeviceInfo a2dp = device(TYPE_BLUETOOTH_A2DP, 12, true);
    private final AudioDeviceInfo le = device(TYPE_BLE_HEADSET, 13, true);

    private static class Track implements AudioRouting {
        AudioDeviceInfo preferred, actual;
        int requests;
        @Override public boolean setPreferredDevice(AudioDeviceInfo target) {
            requests++;
            preferred = target;
            return true;
        }
        @Override public AudioDeviceInfo getPreferredDevice() { return preferred; }
        @Override public AudioDeviceInfo getRoutedDevice() { return actual; }
        @Override public void addOnRoutingChangedListener(OnRoutingChangedListener l, Handler h) {}
        @Override public void removeOnRoutingChangedListener(OnRoutingChangedListener l) {}
    }

    @Test public void phoneMicAndBluetoothMediaAreIndependent() {
        AudioManager manager = RuntimeEnvironment.getApplication().getSystemService(AudioManager.class);
        AudioDeviceInfo headsetMic = device(TYPE_BLUETOOTH_SCO, 7, false);
        AudioDeviceInfo handset = device(TYPE_BUILTIN_MIC, 8, false);
        shadowOf(manager).addInputDevice(headsetMic, false);
        assertNull(AudioRoutes.builtin(manager));
        shadowOf(manager).addInputDevice(handset, false);
        assertSame(handset, AudioRoutes.builtin(manager));
        assertFalse(AudioRoutes.phoneMic(headsetMic));
        assertFalse(AudioRoutes.phoneMic(null));
        assertFalse(AudioRoutes.bluetooth(headsetMic));
        assertFalse(AudioRoutes.bluetooth(device(TYPE_BLUETOOTH_SCO, 9, true)));
        assertFalse(AudioRoutes.bluetooth(device(TYPE_BLUETOOTH_A2DP, 0, true)));
        assertFalse(AudioRoutes.bluetooth(speaker));
        assertTrue(AudioRoutes.bluetooth(a2dp));
        assertTrue(AudioRoutes.bluetooth(le));
    }

    @Test public void requestsBluetoothOnceAndRequiresActualPlaybackOnSameDevice() {
        var route = new AudioRoutes.MediaOutput(List.of(a2dp));
        Track track = new Track();
        track.actual = speaker;
        assertFalse(route.ready(track));
        assertSame(a2dp, track.preferred);
        assertFalse(route.ready(track));
        track.actual = null;
        assertFalse(route.ready(track));
        track.actual = a2dp;
        assertTrue(route.ready(track));
        track.actual = le;
        assertFalse(route.ready(track));
        assertFalse(route.matches(speaker));
        assertFalse(route.matches(null));
        assertEquals(1, track.requests);
    }

    @Test public void multipleOutputsFollowAndroidMediaChoiceAndRejectLateArrivals() {
        var route = new AudioRoutes.MediaOutput(List.of(a2dp, le));
        Track track = new Track();
        track.actual = speaker;
        assertFalse(route.ready(track));
        track.actual = device(TYPE_BLUETOOTH_A2DP, 14, true);
        assertFalse(route.ready(track));
        assertEquals(0, track.requests);
        track.actual = le;
        assertFalse(route.ready(track));
        assertSame(le, track.preferred);
        assertTrue(route.ready(track));
        track.actual = a2dp;
        assertFalse(route.ready(track));
        assertEquals(1, track.requests);
    }

    private final List<Integer> codes = new ArrayList<>();
    private Session session() {
        return new Session(RuntimeEnvironment.getApplication(), Runnable::run, new Session.Ui() {
            @Override public void status(int code, String message) { codes.add(code); }
            @Override public void transcript(int speaker, boolean original, String delta) { fail(); }
        }, true);
    }

    @Test public void websocketConnectionAloneDoesNotConfirmAudio() {
        try (Session session = session()) {
            session.onStatus(0, "Opening");
            session.onStatus(3, "Connected");
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(List.of(0), codes);
            session.onAudioReady();
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(List.of(0, 3), codes);
        }
    }

    @Test public void stopBeforeVerificationDoesNotExposeStaleRoute() {
        Session session = session();
        session.onStatus(0, "Opening");
        session.onStatus(3, "Connected");
        shadowOf(Looper.getMainLooper()).idle();
        session.close();
        session.onAudioReady();
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(List.of(0), codes);
    }
}
