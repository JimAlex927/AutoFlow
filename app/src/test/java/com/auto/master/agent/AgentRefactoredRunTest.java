package com.auto.master.agent;

import org.junit.Test;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public class AgentRefactoredRunTest {
    private static class Device implements AgentEngine.Environment {
        int observations, attempts, accepted, rejectCount;
        public AgentEngine.Observation observe() { return new AgentEngine.Observation("o" + ++observations, "page", "{}", null); }
        public boolean isFresh(AgentEngine.Observation o) { throw new AssertionError("Never gate on page changes"); }
        public boolean approve(AgentEngine.Action a) { return true; }
        public String execute(AgentEngine.Action a, AgentEngine.Observation o) throws Exception {
            attempts++;
            if (rejectCount-- > 0) throw new AgentActionExecutor.NotDispatched("target_missing", "target missing; no dispatch");
            accepted++; return "accepted";
        }
    }
    private AgentEngine.Action action(String tool, AgentEngine.Observation o) {
        AgentEngine.Action a = new AgentEngine.Action(); a.tool = tool; a.observation_id = o.id; a.element_id = "e1"; return a;
    }
    @Test public void knownPreDispatchFailureReplansWithNewObservationAndStructuredResult() {
        Device device = new Device(); device.rejectCount = 1;
        AgentEngine.Result result = new AgentEngine().run("test", 3, () -> 0, (t, o, h) -> {
            if (device.observations == 2) {
                assertTrue(h.get(0).contains("not_dispatched")); assertTrue(h.get(0).contains("target_missing")); assertEquals("o2", o.id);
            }
            return action(device.accepted == 1 ? "finish" : "tap", o);
        }, device, log -> {});
        assertTrue(result.completed()); assertEquals(3, result.steps); assertEquals(1, result.actionsExecuted);
        assertEquals(1, result.replans); assertEquals(2, device.attempts);
    }
    @Test public void repeatedTargetFailuresAreBoundedAndDoNotPretendActionsExecuted() {
        Device device = new Device(); device.rejectCount = 100;
        AgentEngine.Result result = new AgentEngine().run("test", 100, () -> 0,
                (t, o, h) -> action("tap", o), device, log -> {});
        assertEquals("needs_user", result.status); assertEquals("target_unavailable", result.reasonCode);
        assertEquals(4, device.attempts); assertEquals(0, result.actionsExecuted);
    }
    @Test public void typedRejectionClearsPendingIntentButUnknownFailureNeverDoes() throws Exception {
        AgentContinuousOptions options = new AgentContinuousOptions();
        Device device = new Device(); device.rejectCount = 1;
        AgentEngine.Observation o = device.observe();
        AgentActionExecutor executor = new AgentActionExecutor();
        assertFalse(executor.execute(device, action("tap", o), o, options).dispatched);
        assertFalse(options.state.pendingAction);
        Device unknown = new Device() {
            public String execute(AgentEngine.Action a, AgentEngine.Observation observation) throws Exception {
                throw new AgentEngine.AgentFailure("result unknown");
            }
        };
        try { executor.execute(unknown, action("tap", o), o, options); fail(); }
        catch (AgentEngine.AgentFailure expected) { assertTrue(options.state.pendingAction); }
    }
    @Test public void observationRetriesDoNotConsumePlanningBudgetButHaveTheirOwnLimit() {
        Device device = new Device(); AtomicInteger reads = new AtomicInteger();
        AgentEngine.Environment environment = new AgentEngine.Environment() {
            public AgentEngine.Observation observe() throws Exception {
                if (reads.incrementAndGet() < 3) throw new AgentEngine.ObservationInvalidated();
                return device.observe();
            }
            public boolean isFresh(AgentEngine.Observation o) { return true; }
            public boolean approve(AgentEngine.Action a) { return true; }
            public String execute(AgentEngine.Action a, AgentEngine.Observation o) { fail(); return ""; }
        };
        AgentEngine.Result result = new AgentEngine().run("test", 1, () -> 0, (t, o, h) -> action("finish", o), environment, log -> {});
        assertTrue(result.completed()); assertEquals(1, result.steps); assertEquals(3, reads.get());
    }
    @Test public void invalidObservationLimitIsSeparateFromModelAndTargetRecovery() throws Exception {
        AgentRunRecovery recovery = new AgentRunRecovery();
        for (int i = 0; i < 6; i++) recovery.invalidObservation();
        try { recovery.invalidObservation(); fail(); } catch (AgentEngine.HandoffRequired expected) { assertEquals("observation_unavailable", expected.reasonCode); }
        recovery.observed(); recovery.invalidObservation();
        assertEquals(1, recovery.replanTarget()); assertEquals(1, recovery.retryModel());
        recovery.executed(); assertEquals(1, recovery.replanTarget()); assertEquals(2, recovery.retryModel());
    }
    @Test public void idleBackoffIsBoundedAndResetsAfterRealAction() {
        AgentIdleWaiter idle = new AgentIdleWaiter();
        assertEquals(15000, idle.nextInterval(15000)); assertEquals(30000, idle.nextInterval(15000));
        assertEquals(60000, idle.nextInterval(15000)); assertEquals(60000, idle.nextInterval(15000));
        idle.actionExecuted(); assertEquals(15000, idle.nextInterval(15000));
    }
    @Test public void stopDuringTargetRecoveryDoesNotDispatchAgain() {
        Device device = new Device(); device.rejectCount = 100;
        AgentEngine.Result result = new AgentEngine().run("test", 100, () -> {
            if (device.attempts > 0) throw new InterruptedException(); return 0;
        }, (t, o, h) -> action("tap", o), device, log -> {});
        Thread.interrupted(); assertEquals("cancelled", result.status); assertEquals(1, device.attempts); assertEquals(0, device.accepted);
    }
}
