package vn.orggem.interpret;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Looper;
import android.view.View;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.RadioGroup;
import android.widget.TextView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;

/** Offline UI tests. No JNI, credentials, real audio or OpenAI requests. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, qualifiers = "w393dp-h873dp-port-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class MainActivityTest {
    private static MainActivity launch() {
        return Robolectric.buildActivity(MainActivity.class).setup().get();
    }

    @Test public void modelExtractionIsLazyAndRepairsTruncatedFiles() throws IOException {
        MainActivity activity = launch();
        try (Session session = new Session(activity, Runnable::run, activity, false)) {
            if (BuildConfig.API_ONLY) {
                assertThrows(IOException.class, () -> session.prepareModels(1));
                assertThrows(IOException.class, () -> session.prepareModels(2));
                for (String asset : activity.getAssets().list("")) assertFalse(asset.endsWith(".onnx"));
                assertFalse(new File(activity.getNoBackupFilesDir(), "models-v1").exists());
                return;
            }
            File dir = new File(session.prepareModels(0));
            File camp = new File(dir, "camp.onnx");
            File enroll = new File(dir, "enroll.onnx");
            File chunk = new File(dir, "chunk_int8.onnx");
            assertFalse(dir.exists());
            session.prepareModels(1);
            assertEquals(28_281_165L, camp.length());
            assertFalse(enroll.exists());
            assertFalse(chunk.exists());
            try (FileOutputStream trunc = new FileOutputStream(camp)) {
                trunc.write(1);
            }
            session.prepareModels(1);
            assertEquals(28_281_165L, camp.length());
            session.prepareModels(2);
            assertEquals(12_476_014L, enroll.length());
            assertEquals(66_608_910L, chunk.length());
            assertEquals(3, dir.listFiles().length);
        }
    }

    @Test public void defaultsAndPricingFollowSelection() throws IOException {
        MainActivity activity = launch();
        RadioGroup source = activity.findViewById(R.id.source);
        RadioGroup mode = activity.findViewById(R.id.mode);
        TextView cost = activity.findViewById(R.id.cost);
        View hint = activity.findViewById(R.id.filter_hint);
        assertEquals(BuildConfig.API_ONLY ? 2 : 4, mode.getChildCount());
        if (BuildConfig.API_ONLY) {
            assertEquals("RPA Trans API", activity.getString(R.string.app_name));
            assertTrue(find(activity, "Nói cùng lúc").isEmpty());
            assertTrue(find(activity, "Nói lần lượt").isEmpty());
        }
        assertEquals(source.getChildAt(0).getId(), source.getCheckedRadioButtonId());
        assertEquals(mode.getChildAt(0).getId(), mode.getCheckedRadioButtonId());
        assertEquals(3, activity.selectedMode());
        assertEquals(0, activity.selectedSource());
        assertEquals(View.GONE, source.getVisibility());
        assertEquals(View.GONE, hint.getVisibility());
        assertTrue(cost.getText().toString().startsWith("1 phiên"));
        capture(activity, "setup");
        mode.getChildAt(1).performClick();
        assertEquals(0, activity.selectedMode());
        assertEquals(View.VISIBLE, source.getVisibility());
        assertTrue(cost.getText().toString().startsWith("1 phiên"));
        for (int i = 1; i <= 2; i++) {
            source.getChildAt(i).performClick();
            if (!BuildConfig.API_ONLY) mode.getChildAt(i + 1).performClick();
            assertEquals(BuildConfig.API_ONLY ? 0 : i, activity.selectedMode());
            assertEquals(i, activity.selectedSource());
            assertEquals(View.VISIBLE, hint.getVisibility());
            assertTrue(cost.getText().toString().startsWith(BuildConfig.API_ONLY ? "1 phiên" : "3 phiên"));
        }
        mode.getChildAt(0).performClick();
        assertEquals(3, activity.selectedMode());
        assertEquals(0, activity.selectedSource());
        assertEquals(View.GONE, source.getVisibility());
        assertEquals(View.GONE, hint.getVisibility());
        assertTrue(cost.getText().toString().startsWith("1 phiên"));
        mode.getChildAt(1).performClick();
        assertEquals(2, activity.selectedSource());
        assertEquals(View.VISIBLE, hint.getVisibility());
    }

    @Test public void setupFollowsMediaHeadsetUntilUserChoosesCaptions() {
        MainActivity activity = launch();
        var manager = shadowOf(activity.getSystemService(AudioManager.class));
        CompoundButton voice = activity.findViewById(R.id.voice);
        AudioDeviceInfo headset = AudioDevices.device(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, 12, true);
        manager.addOutputDevice(AudioDevices.device(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, 11, true), true);
        assertFalse(voice.isChecked());
        manager.addOutputDevice(headset, true);
        assertTrue(voice.isChecked());
        assertEquals(1, find(activity, "đầu ra đa phương tiện").size());
        manager.removeOutputDevice(headset, true);
        assertFalse(voice.isChecked());
        manager.addOutputDevice(headset, true);
        voice.performClick();
        assertFalse(voice.isChecked());
        manager.removeOutputDevice(headset, true);
        manager.addOutputDevice(headset, true);
        assertFalse(voice.isChecked());
    }

    @Test public void resumeRescansDevicesAndPreservesExplicitVoiceRequest() {
        var controller = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = controller.get();
        var manager = shadowOf(activity.getSystemService(AudioManager.class));
        CompoundButton voice = activity.findViewById(R.id.voice);
        AudioDeviceInfo headset = AudioDevices.device(AudioDeviceInfo.TYPE_BLE_HEADSET, 14, true);
        controller.pause();
        manager.addOutputDevice(headset, true);
        assertFalse(voice.isChecked());
        controller.resume();
        assertTrue(voice.isChecked());
        voice.performClick();
        voice.performClick();
        manager.removeOutputDevice(headset, true);
        assertTrue(voice.isChecked());
    }

    @Test public void headsetChangesCannotSwitchALiveCaptionSessionToSpeech() {
        MainActivity activity = launch();
        var manager = shadowOf(activity.getSystemService(AudioManager.class));
        CompoundButton voice = activity.findViewById(R.id.voice);
        activity.showLive(0, 0, false);
        manager.addOutputDevice(AudioDevices.device(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, 12, true), true);
        assertFalse(voice.isChecked());
        activity.status(3, "");
        assertEquals(1, find(activity, "Micrô điện thoại → phụ đề").size());
        activity.status(2, "Đã dừng");
        assertTrue(find(activity, "Micrô điện thoại → phụ đề").isEmpty());
        activity.findViewById(R.id.action).performClick();
        assertTrue(voice.isChecked());
    }

    @Test public void ultraShowsIncomingTranslationBeforeSourceTextAndClearsMetrics() throws IOException {
        MainActivity activity = launch();
        activity.showLive(0, 3, true);
        TextView metrics = activity.findViewById(R.id.latency);
        assertNotNull(metrics);
        assertTrue(find(activity, "Micrô điện thoại → tai nghe Bluetooth").isEmpty());
        activity.status(3, "Đang dịch trực tiếp");
        assertEquals(1, find(activity, "Micrô điện thoại → tai nghe Bluetooth").size());
        String translation = "Cuộc họp bắt đầu lúc chín giờ. Mình gặp nhau ở cửa chính nhé.";
        activity.transcript(0, false, translation);
        assertEquals(1, find(activity, translation).size());
        activity.transcript(1, false, "Unused lane");
        assertTrue(find(activity, "Unused lane").isEmpty());
        activity.transcript(0, true, "The meeting starts at nine. Let’s meet at the main entrance.");
        String sample = "RTT 86 ms   ·   Bộ đệm 32 ms\nGiọng đầu tiên 1,4 s\nSố liệu minh họa";
        activity.metrics(sample);
        assertEquals(sample, metrics.getText().toString());
        capture(activity, "ultra");
        activity.onStop();
        activity.metrics("Late");
        assertNull(activity.findViewById(R.id.latency));
        assertTrue(find(activity, translation).isEmpty());
        activity.showLive(0, 0, false);
        activity.metrics("Ignored");
        assertNull(activity.findViewById(R.id.latency));
        assertTrue(find(activity, "Ignored").isEmpty());
    }

    @Test public void ultraDeclinesVoiceWithoutHeadphonesAndStillAllowsCaptions() {
        MainActivity activity = launch();
        shadowOf(activity.getApplication()).denyPermissions(Manifest.permission.RECORD_AUDIO);
        ((EditText) activity.findViewById(R.id.token)).setText("ek_simulated");
        ((CheckBox) activity.findViewById(R.id.consent)).setChecked(true);
        CompoundButton voice = activity.findViewById(R.id.voice);
        voice.setChecked(true);
        activity.findViewById(R.id.action).performClick();
        assertTrue(((TextView) activity.findViewById(R.id.warning))
                .getText().toString().contains("tai nghe Bluetooth"));
        assertNull(shadowOf(activity).getLastRequestedPermission());
        voice.setChecked(false);
        activity.findViewById(R.id.action).performClick();
        assertNotNull(shadowOf(activity).getLastRequestedPermission());
    }

    @Test public void credentialsAndConsentAreCheckedBeforeRecording() {
        MainActivity activity = launch();
        int flags = activity.getWindow().getAttributes().flags;
        assertTrue((flags & WindowManager.LayoutParams.FLAG_SECURE) != 0);
        EditText token = activity.findViewById(R.id.token);
        assertFalse(token.isSaveEnabled());
        View action = activity.findViewById(R.id.action);
        TextView warning = activity.findViewById(R.id.warning);
        token.setText("sk-bad header");
        action.performClick();
        assertEquals("", token.getText().toString());
        assertTrue(warning.getText().toString().contains("ek_"));
        token.setText("sk-proj-test-only");
        action.performClick();
        assertTrue(warning.getText().toString().contains("đồng ý"));
        assertFalse(new ApiKeyVault(activity).hasSavedKey());
        token.setText("ek_simulated");
        action.performClick();
        assertTrue(warning.getText().toString().contains("đồng ý"));
    }

    @Test public void deniedMicrophoneDoesNotSaveOrStartAndLeavingClearsSecrets() {
        MainActivity activity = launch();
        shadowOf(activity.getApplication()).denyPermissions(Manifest.permission.RECORD_AUDIO);
        EditText token = activity.findViewById(R.id.token);
        token.setText("sk-proj-test-only");
        CheckBox consent = activity.findViewById(R.id.consent);
        assertFalse(consent.isSaveEnabled());
        consent.setChecked(true);
        ((CompoundButton) activity.findViewById(R.id.voice)).setChecked(false);
        activity.findViewById(R.id.action).performClick();
        var request = shadowOf(activity).getLastRequestedPermission();
        assertNotNull(request);
        activity.onRequestPermissionsResult(request.requestCode, request.requestedPermissions,
                new int[]{PackageManager.PERMISSION_DENIED});
        assertFalse(new ApiKeyVault(activity).hasSavedKey());
        assertTrue(((TextView) activity.findViewById(R.id.warning)).getText().toString().contains("micrô"));
        activity.onStop();
        assertEquals("", token.getText().toString());
        assertFalse(consent.isChecked());
    }

    @Test public void savedKeyNeverPrefillsTheEditorAndEditCanBeCancelled() throws IOException {
        MainActivity activity = launch();
        File file = new File(activity.getNoBackupFilesDir(), "openai-v1.gcm");
        // A placeholder is sufficient. Rendering never decrypts the file.
        assertTrue(file.createNewFile());
        try {
            activity.onStop();
            EditText token = activity.findViewById(R.id.token);
            View change = activity.findViewById(R.id.edit_key);
            View remove = activity.findViewById(R.id.remove_key);
            assertEquals(View.GONE, token.getVisibility());
            assertEquals(View.VISIBLE, remove.getVisibility());
            capture(activity, "saved");
            change.performClick();
            assertEquals(View.VISIBLE, token.getVisibility());
            assertEquals("", token.getText().toString());
            token.setText("sk-proj-unsaved");
            change.performClick();
            assertEquals("", token.getText().toString());
            assertEquals(View.GONE, token.getVisibility());
            assertTrue(file.exists());
        } finally {
            assertTrue(file.delete());
        }
    }

    @Test public void captionsRemainSeparateAndOldCallbacksAreDiscarded() throws IOException {
        MainActivity activity = launch();
        Session stale = new Session(activity, Runnable::run, activity, false);
        stale.onText(0, false, "Unwanted");
        stale.close();
        activity.showLive(0, BuildConfig.API_ONLY ? 0 : 1, true);
        stale.onText(1, false, "Unwanted");
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(find(activity, "Unwanted").isEmpty());
        activity.status(3, "Đang dịch trực tiếp");
        String[] input = {"When are we going to start?", "九点半，来得及。", "Great, see you then!"};
        String[] output = {"Khi nào chúng ta bắt đầu?", "Chín giờ rưỡi, vẫn kịp mà.",
                "Tuyệt, hẹn gặp lại lúc đó!"};
        for (int i = 0; i < (BuildConfig.API_ONLY ? 1 : 3); i++) {
            activity.transcript(i, true, input[i]);
            activity.transcript(i, false, output[i]);
        }
        for (int i = 0; i < (BuildConfig.API_ONLY ? 1 : 3); i++) {
            assertEquals(1, find(activity, input[i]).size());
            assertEquals(1, find(activity, output[i]).size());
        }
        capture(activity, "live");
        activity.transcript(0, false, "x".repeat(5000));
        assertTrue(find(activity, output[0]).isEmpty());
        find(activity, "Xem thêm").get(0).performClick();
        TextView expanded = (TextView) find(activity, "xxxx").get(0);
        assertEquals(2400, expanded.getText().length());
        activity.onStop();
        assertTrue(find(activity, output[1]).isEmpty());
    }

    private static ArrayList<View> find(MainActivity activity, String value) {
        ArrayList<View> views = new ArrayList<>();
        activity.getWindow().getDecorView().findViewsWithText(views, value, View.FIND_VIEWS_WITH_TEXT);
        return views;
    }

    private static void capture(MainActivity activity, String name) throws IOException {
        View screen = activity.getWindow().getDecorView();
        int width = 786, height = 1746;
        screen.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        screen.layout(0, 0, width, height);
        Bitmap image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        screen.draw(new Canvas(image));
        File directory = new File(System.getProperty("rpa.ui.dir"));
        assertTrue(directory.isDirectory() || directory.mkdirs());
        try (FileOutputStream file = new FileOutputStream(new File(directory, name + ".png"))) {
            assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, file));
        } finally {
            image.recycle();
        }
    }
}
