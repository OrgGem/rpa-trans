package vn.orggem.interpret;

import static org.junit.Assert.*;
import org.junit.Test;
import org.webrtc.RTCStats;
import org.webrtc.RTCStatsReport;
import java.util.Map;

public class RtcMetricsTest {
    private static RTCStatsReport report(int count, double delay) {
        return new RTCStatsReport(0, Map.of(
                "t", new RTCStats(0, "transport", "t", Map.of("selectedCandidatePairId", "p")),
                "p", new RTCStats(0, "candidate-pair", "p", Map.of("currentRoundTripTime", 0.086)),
                "a", new RTCStats(0, "inbound-rtp", "a", Map.of("kind", "audio",
                        "jitterBufferDelay", delay, "jitterBufferEmittedCount", count))));
    }

    @Test public void measurementsComeFromSelectedPairAndCurrentInterval() {
        RtcMetrics metrics = new RtcMetrics(true);
        String initial = metrics.report(report(100, 3.2));
        assertTrue(initial.contains("RTT 86 ms"));
        assertTrue(initial.contains("Bộ đệm 32 ms"));
        assertTrue(initial.contains("Giọng đầu tiên …"));
        assertTrue(metrics.report(report(200, 4.2)).contains("Bộ đệm 10 ms"));
        assertTrue(metrics.report(report(10, 0.2)).contains("Bộ đệm 20 ms"));
        assertFalse(new RtcMetrics(false).report(report(200, 4.2)).contains("Giọng đầu tiên"));
        assertTrue(new RtcMetrics(true).report(new RTCStatsReport(0, Map.of())).contains("RTT …"));
    }

    @Test public void transportMayAppearBeforeTheSelectedPair() {
        RtcMetrics metrics = new RtcMetrics(true);
        RTCStats transport = new RTCStats(0, "transport", "t", Map.of());
        assertTrue(metrics.report(new RTCStatsReport(0, Map.of("t", transport))).contains("RTT …"));
        RTCStats nominated = new RTCStats(0, "candidate-pair", "n",
                Map.of("nominated", true, "state", "succeeded", "currentRoundTripTime", 0.025));
        assertTrue(metrics.report(new RTCStatsReport(0, Map.of("t", transport, "n", nominated)))
                .contains("RTT 25 ms"));
    }

    @Test public void ignoresClicksAndTimesOnlyTheFirstAudibleBlock() {
        RtcMetrics.Onset onset = new RtcMetrics.Onset();
        onset.measure(1000, 50);
        onset.measure(0, 60);
        assertEquals(-1, onset.time);
        for (long now = 200; now < 300; now += 10) onset.measure(400, now);
        assertEquals(200, onset.time);
        assertTrue(RtcMetrics.firstVoice(200, 1600).matches("1[.,]4 s"));
        assertEquals("…", RtcMetrics.firstVoice(200, -1));
    }
}
