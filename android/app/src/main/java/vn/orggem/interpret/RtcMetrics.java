package vn.orggem.interpret;

import android.os.SystemClock;

import org.webrtc.RTCStats;
import org.webrtc.RTCStatsReport;

import java.util.Locale;
import java.util.Map;

/** Observes audio, never delays or releases it. No audio samples are retained. */
final class RtcMetrics {
    private final boolean voice;
    private final Onset microphone = new Onset();
    private final Onset playout = new Onset();
    private double lastDelay = Double.NaN, lastCount = Double.NaN;
    private String stream;
    private long bufferMs = -1;

    RtcMetrics(boolean voice) {
        this.voice = voice;
    }

    // Ignore isolated clicks and low background noise. The first speech estimate
    // is not an acoustic measurement at the Bluetooth earpiece.
    static final class Onset {
        private int run;
        private long first;
        volatile long time = -1;
        void measure(int rms, long now) {
            if (time >= 0) return;
            if (rms < 180) {
                run = 0;
                return;
            }
            if (run++ == 0) first = now;
            if (run >= 3) time = first;
        }
    }

    void input(byte[] pcm) {
        if (voice && microphone.time < 0) {
            microphone.measure(Engine.pcmLevel(pcm), SystemClock.elapsedRealtime());
        }
    }

    void output(byte[] pcm) {
        if (voice && microphone.time >= 0 && playout.time < 0) {
            playout.measure(Engine.pcmLevel(pcm), SystemClock.elapsedRealtime());
        }
    }

    private static double number(Map<String, Object> row, String key) {
        Object value = row.get(key);
        return value instanceof Number n ? n.doubleValue() : Double.NaN;
    }

    // WebRTC reports cumulative seconds and samples. Use the latest interval.
    private void updateBuffer(RTCStats audio) {
        Map<String, Object> row = audio.getMembers();
        double delay = number(row, "jitterBufferDelay");
        double count = number(row, "jitterBufferEmittedCount");
        if (!Double.isFinite(delay) || !Double.isFinite(count) || delay < 0 || count <= 0) return;
        if (audio.getId().equals(stream) && count == lastCount && delay == lastDelay) return;
        boolean continuous = audio.getId().equals(stream) && count > lastCount && delay >= lastDelay;
        double mean = continuous ? (delay - lastDelay) / (count - lastCount) : delay / count;
        bufferMs = Math.round(mean * 1000);
        lastCount = count;
        lastDelay = delay;
        stream = audio.getId();
    }

    String report(RTCStatsReport report) {
        Map<String, RTCStats> rows = report.getStatsMap();
        RTCStats pair = null;
        for (RTCStats stat : rows.values()) {
            Map<String, Object> row = stat.getMembers();
            if ("transport".equals(stat.getType())) {
                Object id = row.get("selectedCandidatePairId");
                RTCStats selected = id instanceof String ? rows.get(id) : null;
                if (selected != null) pair = selected;
            } else if (pair == null && "candidate-pair".equals(stat.getType())
                    && Boolean.TRUE.equals(row.get("nominated")) && "succeeded".equals(row.get("state"))) {
                pair = stat;
            } else if ("inbound-rtp".equals(stat.getType())
                    && ("audio".equals(row.get("kind")) || "audio".equals(row.get("mediaType")))) {
                updateBuffer(stat);
            }
        }
        double seconds = pair == null ? Double.NaN : number(pair.getMembers(), "currentRoundTripTime");
        long rtt = Double.isFinite(seconds) && seconds >= 0 ? Math.round(seconds * 1000) : -1;
        String network = "RTT " + millis(rtt);
        if (!voice) return network + "  ·  Chỉ phụ đề";
        return network + "  ·  Bộ đệm " + millis(bufferMs)
                + "\nGiọng đầu tiên " + firstVoice(microphone.time, playout.time);
    }

    static String firstVoice(long input, long output) {
        return input < 0 || output < input ? "…" :
                String.format(Locale.forLanguageTag("vi-VN"), "%.1f s", (output - input) / 1000.0);
    }

    private static String millis(long value) {
        return value < 0 ? "…" : value + " ms";
    }
}
