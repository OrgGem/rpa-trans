package vn.orggem.interpret;

import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.AudioRouting;
import android.os.Build;

import java.util.ArrayList;
import java.util.List;

/** Independent capture and media playback. Never request a duplex Bluetooth call route. */
final class AudioRoutes {
    private AudioRoutes() {}

    static boolean phoneMic(AudioDeviceInfo device) {
        return device != null && device.isSource()
                && device.getType() == AudioDeviceInfo.TYPE_BUILTIN_MIC;
    }

    static AudioDeviceInfo builtin(AudioManager manager) {
        for (AudioDeviceInfo device : manager.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            if (phoneMic(device)) return device;
        }
        return null;
    }

    static boolean bluetooth(AudioDeviceInfo device) {
        return device != null && device.isSink() && device.getId() > 0
                && (device.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                || (Build.VERSION.SDK_INT >= 31 && device.getType() == AudioDeviceInfo.TYPE_BLE_HEADSET));
    }

    /** Snapshot when starting, before network setup. Later arrivals cannot take over. */
    static MediaOutput mediaOutput(AudioManager manager) {
        if (manager == null) return null;
        List<AudioDeviceInfo> devices = new ArrayList<>();
        for (AudioDeviceInfo device : manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            if (bluetooth(device)) devices.add(device);
        }
        return devices.isEmpty() ? null : new MediaOutput(devices);
    }

    static final class MediaOutput {
        private final List<AudioDeviceInfo> candidates;
        private int targetId = -1;

        MediaOutput(List<AudioDeviceInfo> candidates) {
            this.candidates = candidates;
        }

        // During setup the track plays silence. With multiple devices, only accept
        // the one Android actually selected for media, never the first in the list.
        boolean ready(AudioRouting track) {
            if (targetId != -1) return matches(track.getRoutedDevice());
            AudioDeviceInfo target;
            if (candidates.size() == 1) {
                target = candidates.get(0);
            } else {
                target = track.getRoutedDevice();
                if (!bluetooth(target)) return false;
                if (candidates.stream().noneMatch(d -> d.getId() == target.getId())) return false;
            }
            targetId = target.getId();
            // Some drivers decline the preference even when already routed correctly.
            // On the next check use the actual route, never the request's return value.
            track.setPreferredDevice(target);
            return false;
        }

        boolean matches(AudioDeviceInfo device) {
            return bluetooth(device) && device.getId() == targetId;
        }
    }
}
