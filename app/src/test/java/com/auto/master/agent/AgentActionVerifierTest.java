package com.auto.master.agent;

import org.junit.Test;
import static org.junit.Assert.*;

public class AgentActionVerifierTest {
    private static final class Clock implements AgentFrameAwaiter.Timing {
        long now;
        public long nowMs() { return now; }
        public void sleep(long ms) { now += ms; }
    }

    @Test public void acceptedClickWithNoChangeIsNotDescribedAsOpeningAContact() throws Exception {
        Clock clock = new Clock();
        AgentActionVerifier.Result result = AgentActionVerifier.observe("list", () -> "list", () -> 0, clock, 1500);
        assertEquals(AgentActionVerifier.Change.UNCHANGED, result.change);
        assertEquals(1500, clock.now);
        assertTrue(result.feedback("tap").contains("未观察到窗口/控件树变化"));
        assertTrue(result.feedback("tap").contains("不证明目标好友"));
        assertTrue(result.feedback("tap").contains("不能盲目重发"));
    }

    @Test public void changedPageIsEvidenceButNotProofOfTheCorrectRecipient() throws Exception {
        Clock clock = new Clock();
        AgentActionVerifier.Result result = AgentActionVerifier.observe("list",
                () -> clock.now >= 200 ? "conversation" : "list", () -> 0, clock, 1500);
        assertEquals(AgentActionVerifier.Change.CHANGED_STABLE, result.change);
        assertEquals(500, clock.now);
        assertTrue(result.feedback("tap").contains("必须根据新观察核对目标"));
    }

    @Test public void animatedPagesDoNotCauseAnUnboundedVerificationLoop() throws Exception {
        Clock clock = new Clock();
        AgentActionVerifier.Result result = AgentActionVerifier.observe("before", () -> "ad:" + clock.now, () -> 0, clock, 1500);
        assertEquals(AgentActionVerifier.Change.CHANGED_UNSTABLE, result.change);
        assertEquals(1500, clock.now);
    }

    @Test public void transientChangeReturningToOriginalPageIsNotTreatedAsNavigationSuccess() throws Exception {
        Clock clock = new Clock();
        AgentActionVerifier.Result result = AgentActionVerifier.observe("list",
                () -> clock.now < 200 ? "pressed feedback" : "list", () -> 0, clock, 1500);
        assertEquals(AgentActionVerifier.Change.UNCHANGED, result.change);
    }

    @Test public void pauseDoesNotConsumeLocalVerificationBudget() throws Exception {
        Clock clock = new Clock(); boolean[] paused = {false};
        AgentActionVerifier.Result result = AgentActionVerifier.observe("list", () -> clock.now >= 5300 ? "chat" : "list",
                () -> { if (!paused[0] && clock.now >= 100) { paused[0] = true; clock.now += 5000; } return paused[0] ? 1 : 0; },
                clock, 1500);
        assertEquals(AgentActionVerifier.Change.CHANGED_STABLE, result.change);
        assertTrue(clock.now >= 5600);
        assertTrue(clock.now < 6500);
    }

    @Test public void cancellationStopsBeforeAnyFurtherObservation() throws Exception {
        Clock clock = new Clock(); int[] observations = {0};
        try {
            AgentActionVerifier.observe("list", () -> { observations[0]++; return "list"; },
                    () -> { if (clock.now >= 100) throw new InterruptedException(); return 0; }, clock, 1500);
            fail();
        } catch (InterruptedException expected) {}
        assertEquals(0, observations[0]);
        assertEquals(100, clock.now);
    }
}
