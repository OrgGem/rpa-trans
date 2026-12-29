package vn.orggem.interpret;

import static org.junit.Assert.*;
import org.junit.Test;
import org.webrtc.SessionDescription;
import java.io.IOException;

public class RtcCallTest {
    @Test public void checksNativeBootstrapBeforeLoadingWebRtc() {
        ClassLoader sdk = getClass().getClassLoader();
        assertTrue(RtcCall.hasBootstrap(sdk));
        ClassLoader stripped = new ClassLoader(sdk) {
            @Override public Class<?> loadClass(String name) throws ClassNotFoundException {
                if (name.equals("org.jni_zero.JniZero")) throw new ClassNotFoundException(name);
                return super.loadClass(name);
            }
        };
        assertFalse(RtcCall.hasBootstrap(stripped));
    }

    @Test public void offerAndDescriptionCallbacksAreDistinctAndFailureIsSanitized() throws Exception {
        RtcCall.Step offer = new RtcCall.Step();
        SessionDescription description = new SessionDescription(SessionDescription.Type.OFFER, "mock");
        offer.onCreateSuccess(description);
        assertSame(description, offer.result());
        RtcCall.Step local = new RtcCall.Step();
        local.onSetSuccess();
        assertNull(local.result());
        RtcCall.Step remote = new RtcCall.Step();
        remote.onSetFailure("private SDP");
        assertFalse(assertThrows(IOException.class, remote::result).getMessage().contains("private"));
        RtcCall.Step cancelled = new RtcCall.Step();
        cancelled.done.countDown();
        assertThrows(IOException.class, cancelled::result);
    }
}
