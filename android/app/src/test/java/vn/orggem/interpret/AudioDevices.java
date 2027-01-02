package vn.orggem.interpret;

import android.media.AudioDeviceInfo;
import android.util.SparseIntArray;

import org.robolectric.shadows.AudioDeviceInfoBuilder;
import org.robolectric.util.ReflectionHelpers;

/** Robolectric's builder only sets the output type, with a zero handle and no role. */
final class AudioDevices {
    static AudioDeviceInfo device(int type, int id, boolean sink) {
        AudioDeviceInfo result = AudioDeviceInfoBuilder.newBuilder().setType(type).build();
        Object port = ReflectionHelpers.getField(result, "mPort");
        Object handle = ReflectionHelpers.getField(port, "mHandle");
        ReflectionHelpers.setField(handle, "mId", id);
        ReflectionHelpers.setField(port, "mRole", sink ? 2 : 1);
        if (!sink) {
            SparseIntArray inputs = ReflectionHelpers.getStaticField(
                    AudioDeviceInfo.class, "EXT_TO_INT_INPUT_DEVICE_MAPPING");
            if (inputs.get(type) != 0) ReflectionHelpers.setField(port, "mType", inputs.get(type));
        }
        return result;
    }
}
