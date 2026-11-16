package com.auto.master.agent;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public class AgentCaptureRecoveryTest {
    private static AgentFrameAwaiter.Unavailable unavailable(AgentFrameAwaiter.Reason reason) {
        return new AgentFrameAwaiter.Unavailable(reason, "controlled capture diagnostic");
    }
    private static class Device implements AgentEngine.Environment {
        int observations, checks, actions, approvals, recoveries, observeFailures, failCheck;
        AgentFrameAwaiter.Reason failure = AgentFrameAwaiter.Reason.FRAME_TIMEOUT;
        public AgentEngine.Observation observe() throws Exception {
            observations++;
            if (observeFailures-- > 0) throw unavailable(failure);
            return new AgentEngine.Observation("o" + observations, "page" + observations, "{}", null);
        }
        public boolean isFresh(AgentEngine.Observation observation) throws Exception {
            if (++checks == failCheck) throw unavailable(failure);
            return true;
        }
        public boolean approve(AgentEngine.Action action) { approvals++; return true; }
        public String execute(AgentEngine.Action action, AgentEngine.Observation observation) throws Exception {
            actions++; return "accepted; inspect next observation";
        }
        public void recoverCapture() { recoveries++; }
    }
    private AgentEngine.Action action(String tool, AgentEngine.Observation observation) {
        AgentEngine.Action action = new AgentEngine.Action(); action.tool = tool;
        action.observation_id = observation.id; action.x = .5; action.y = .5;
        action.memory = "No unverified submission is to be replayed";
        return action;
    }
    private AgentContinuousOptions options() {
        AgentContinuousOptions options = new AgentContinuousOptions(); options.timing = ms -> {}; return options;
    }
    @Test public void transientObservationTimeoutRecoversBeforeAnyModelOrDeviceCall() {
        Device device = new Device(); device.observeFailures = 2;
        AtomicInteger calls = new AtomicInteger();
        AgentEngine.Result result = new AgentEngine().run("read", 1, () -> 0, (task, observation, history) -> {
            assertEquals(2, device.recoveries); calls.incrementAndGet(); return action("finish_task", observation);
        }, device, message -> {}, options());
        assertTrue(result.completed()); assertEquals(1, calls.get()); assertEquals(0, device.actions);
        assertEquals(1, result.steps);
    }
    @Test public void executionDoesNotAcquireAnExtraFrameAfterPlanning() {
        for (int failCheck : new int[]{1, 2}) {
            Device device = new Device(); device.failCheck = failCheck;
            AtomicInteger calls = new AtomicInteger();
            AgentEngine.Result result = new AgentEngine().run("tap", 3, () -> 0, (task, observation, history) -> {
                return action(calls.incrementAndGet() == 1 ? "tap" : "finish_task", observation);
            }, device, message -> {}, options());
            assertTrue(result.completed()); assertEquals(2, calls.get());
            assertEquals(0, device.recoveries); assertEquals(1, device.actions);
            assertEquals(0, device.checks); assertEquals(1, device.approvals);
        }
    }
    @Test public void persistentNoFrameHasBoundedRetriesAndPreservesCheckpoint() {
        Device device = new Device(); device.observeFailures = 100;
        AgentContinuousOptions options = options(); options.state.memory = "keep this state";
        AgentEngine.Result result = new AgentEngine().run("read", 100, () -> 0,
                (task, observation, history) -> { fail("Never request a model without a frame"); return null; },
                device, message -> {}, options);
        assertEquals("needs_user", result.status); assertEquals("capture_unavailable", result.reasonCode);
        assertEquals(3, device.recoveries); assertEquals(4, device.observations);
        assertEquals("keep this state", options.state.memory); assertEquals(0, device.actions);
    }
    @Test public void revokedPermissionAndStoppedSessionAreNotRetriedOrReauthorized() {
        for (AgentFrameAwaiter.Reason reason : new AgentFrameAwaiter.Reason[]{
                AgentFrameAwaiter.Reason.PERMISSION_REQUIRED, AgentFrameAwaiter.Reason.SESSION_STOPPED,
                AgentFrameAwaiter.Reason.START_FAILED}) {
            Device device = new Device(); device.observeFailures = 1; device.failure = reason;
            AgentEngine.Result result = new AgentEngine().run("read", 100, () -> 0,
                    (task, observation, history) -> { fail(); return null; }, device, message -> {}, options());
            assertEquals("needs_user", result.status); assertEquals(0, device.recoveries);
            assertEquals(1, device.observations); assertTrue(result.reasonCode.startsWith("capture_"));
        }
    }
    @Test public void stopDuringRecoveryBackoffPreventsFurtherObservationOrAction() {
        Device device = new Device(); device.observeFailures = 10;
        AgentContinuousOptions options = options(); AtomicInteger sleeps = new AtomicInteger();
        options.timing = ms -> sleeps.incrementAndGet();
        AgentEngine.Result result = new AgentEngine().run("read", 100, () -> {
            if (sleeps.get() >= 2) throw new InterruptedException(); return 0;
        }, (task, observation, history) -> { fail(); return null; }, device, message -> {}, options);
        assertEquals("cancelled", result.status); assertEquals(1, device.observations); assertEquals(0, device.actions);
        Thread.interrupted();
    }
    @Test public void frameFailureInsideExecutionIsNeverRetriedAsAReadFailure() {
        Device device = new Device() {
            public String execute(AgentEngine.Action action, AgentEngine.Observation observation) throws Exception {
                actions++; throw unavailable(AgentFrameAwaiter.Reason.FRAME_TIMEOUT);
            }
        };
        AgentContinuousOptions options = options();
        AgentEngine.Result result = new AgentEngine().run("tap", 100, () -> 0,
                (task, observation, history) -> action("tap", observation), device, message -> {}, options);
        assertEquals("failed", result.status); assertEquals(1, device.actions); assertEquals(0, device.recoveries);
        assertTrue(options.state.pendingAction);
    }
    @Test public void idleReadFailureRecoversWithoutRepeatedFinishOrDeviceAction() {
        Device device = new Device() {
            public boolean isFresh(AgentEngine.Observation observation) throws Exception {
                if (++checks == 1) throw unavailable(AgentFrameAwaiter.Reason.FRAME_TIMEOUT);
                return false;
            }
        };
        AtomicInteger calls = new AtomicInteger();
        AgentEngine.Result result = new AgentEngine().run("wait", 2, () -> 0,
                (task, observation, history) -> action(calls.incrementAndGet() == 1 ? "wait_for_change" : "finish_task", observation),
                device, message -> {}, options());
        assertTrue(result.completed()); assertEquals(2, calls.get()); assertEquals(1, device.recoveries);
        assertEquals(0, device.actions);
    }
    @Test public void frameInvalidationCheckIsNotUsedDuringDirectExecution() {
        Device device = new Device() {
            public boolean isFresh(AgentEngine.Observation observation) throws Exception {
                if (++checks == 1) throw new AgentEngine.ObservationInvalidated(); return true;
            }
        };
        AtomicInteger calls = new AtomicInteger();
        AgentEngine.Result result = new AgentEngine().run("tap", 3, () -> 0,
                (task, observation, history) -> action(calls.incrementAndGet() < 3 ? "tap" : "finish_task", observation),
                device, message -> {}, options());
        assertTrue(result.completed()); assertEquals(2, device.actions); assertEquals(0, device.recoveries);
        assertEquals(0, device.checks);
    }
    @Test public void recoveryHasAnOverallLimitEvenAcrossOtherwiseHealthyRounds() {
        Device device = new Device() {
            public AgentEngine.Observation observe() throws Exception {
                if (++observations % 2 == 1) throw unavailable(AgentFrameAwaiter.Reason.FRAME_TIMEOUT);
                return new AgentEngine.Observation("o" + observations, "page" + observations, "{}", null);
            }
            public boolean isFresh(AgentEngine.Observation observation) { return false; }
        };
        AgentEngine.Result result = new AgentEngine().run("wait", 100, () -> 0,
                (task, observation, history) -> action("wait_for_change", observation), device, message -> {}, options());
        assertEquals("needs_user", result.status); assertEquals("capture_unavailable", result.reasonCode);
        assertEquals(12, device.recoveries); assertEquals(0, device.actions);
    }
    @Test public void oneShotRetainsFailFastBehaviourWithoutBackgroundRecovery() {
        Device device = new Device(); device.observeFailures = 1;
        AgentEngine.Result result = new AgentEngine().run("read", 100, () -> 0,
                (task, observation, history) -> { fail(); return null; }, device, message -> {});
        assertEquals("failed", result.status); assertEquals("capture_frame_timeout", result.reasonCode);
        assertEquals(0, device.recoveries);
    }
}
