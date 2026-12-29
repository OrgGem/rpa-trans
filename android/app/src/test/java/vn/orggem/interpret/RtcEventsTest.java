package vn.orggem.interpret;

import static org.junit.Assert.*;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class RtcEventsTest implements Engine.Listener {
    private final List<String> captions = new ArrayList<>();
    private final List<String> failures = new ArrayList<>();

    @Override public void onStatus(int code, String message) {
        assertEquals(2, code);
        failures.add(message);
    }

    @Override public void onText(int speaker, boolean original, String delta) {
        assertEquals(0, speaker);
        captions.add((original ? "src:" : "vi:") + delta);
    }

    @Override public void onVoice(byte[] pcm) { fail("Audio must come from the media track"); }

    @Test public void rendersTranslationBeforeSourceWithoutAudioOrTextBuffering() {
        RtcEvents.accept("{\"type\":\"session.output_transcript.delta\",\"delta\":\"Xin\"}", this);
        assertEquals(List.of("vi:Xin"), captions);
        RtcEvents.accept("{\"type\":\"session.output_transcript.delta\",\"delta\":\" chào\"}", this);
        RtcEvents.accept("{\"type\":\"session.output_audio.delta\",\"delta\":\"YWI=\"}", this);
        RtcEvents.accept("{\"type\":\"session.input_transcript.delta\",\"delta\":\"你好\"}", this);
        assertEquals(List.of("vi:Xin", "vi: chào", "src:你好"), captions);
        assertTrue(failures.isEmpty());
    }

    @Test public void validatesSessionLanguageAndRedactsRemoteErrors() {
        String template = "{\"type\":\"session.created\",\"session\":{\"audio\":{\"output\":{\"language\":\"vi\"}}}}";
        RtcEvents.accept(template, this);
        assertTrue(failures.isEmpty());
        RtcEvents.accept(template.replace("\"vi\"", "\"en\""), this);
        RtcEvents.accept(template.replace("created", "updated").replace("\"vi\"", "\"fr\""), this);
        RtcEvents.accept("{\"type\":\"error\",\"error\":{\"message\":\"private\"}}", this);
        RtcEvents.accept("{\"type\":\"session.closed\"}", this);
        assertEquals(4, failures.size());
        assertFalse(failures.toString().contains("private"));
    }

    @Test public void unrelatedOrMalformedMessagesDoNotAffectMedia() {
        for (String message : new String[]{null, "bad", "{}", "{\"type\":\"future.event\"}",
                "{\"type\":\"session.output_transcript.delta\",\"delta\":123}",
                "{\"type\":\"session.input_transcript.delta\",\"delta\":null}"}) {
            RtcEvents.accept(message, this);
        }
        assertTrue(captions.isEmpty());
        assertTrue(failures.isEmpty());
    }
}
