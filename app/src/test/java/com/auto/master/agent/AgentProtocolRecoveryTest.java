package com.auto.master.agent;

import org.junit.Test;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.Assert.*;

public class AgentProtocolRecoveryTest {
    private static class Device implements AgentEngine.Environment {
        int observations, actions;
        public AgentEngine.Observation observe() { return new AgentEngine.Observation("o" + ++observations, "screen", "{}", null); }
        public boolean isFresh(AgentEngine.Observation o) { return true; }
        public boolean approve(AgentEngine.Action a) { return true; }
        public String execute(AgentEngine.Action a, AgentEngine.Observation o) { actions++; return "accepted"; }
    }
    private AgentEngine.Action action(String tool, AgentEngine.Observation observation) {
        AgentEngine.Action action = new AgentEngine.Action(); action.tool = tool; action.observation_id = observation.id;
        action.memory = "wait for new incoming messages"; action.x = .5; action.y = .5; return action;
    }
    @Test public void malformedResponseIsCorrectedWithNewObservationAndNoActionReplay() {
        Device device = new Device(); AtomicInteger calls = new AtomicInteger();
        AgentEngine.Result result = new AgentEngine().run("read", 3, () -> 0, (task, observation, history) -> {
            if (calls.incrementAndGet() == 1) throw new AgentEngine.ProtocolFailure("invalid JSON");
            assertEquals("o2", observation.id); assertTrue(history.stream().anyMatch(s -> s.contains("PROTOCOL CORRECTION")));
            return action("finish", observation);
        }, device, message -> {});
        assertTrue(result.completed()); assertEquals(2, calls.get()); assertEquals(0, device.actions);
    }
    @Test public void persistentProtocolErrorsStopAfterThreeResponses() {
        Device device = new Device(); AtomicInteger calls = new AtomicInteger();
        AgentEngine.Result result = new AgentEngine().run("read", 100, () -> 0, (task, observation, history) -> {
            calls.incrementAndGet(); throw new AgentEngine.ProtocolFailure("invalid JSON");
        }, device, message -> {});
        assertEquals("needs_user", result.status); assertEquals("model_protocol_invalid", result.reasonCode);
        assertEquals(3, calls.get()); assertEquals(0, device.actions);
    }
    @Test public void directExecutionDoesNotCallPageFreshnessOnAnimatedPage() {
        Device device = new Device() {
            public boolean isFresh(AgentEngine.Observation o) { throw new AssertionError("Execution must not require whole-page freshness"); }
        };
        AtomicInteger calls = new AtomicInteger();
        AgentEngine.Result result = new AgentEngine().run("tap search", 2, () -> 0,
                (task, observation, history) -> action(calls.incrementAndGet() == 1 ? "tap" : "finish", observation), device, message -> {});
        assertTrue(result.completed()); assertEquals(1, device.actions);
    }
    @Test public void pageChangesCannotCauseAnUnexecutedPlanningLoop() {
        Device device = new Device() { public boolean isFresh(AgentEngine.Observation o) { return false; } };
        AtomicInteger calls = new AtomicInteger();
        AgentEngine.Result result = new AgentEngine().run("tap", 100, () -> 0,
                (task, observation, history) -> action(calls.incrementAndGet() == 1 ? "tap" : "finish", observation), device, message -> {});
        assertTrue(result.completed()); assertEquals(2, calls.get()); assertEquals(1, device.actions);
    }
    @Test(timeout = 5000) public void idleModelRequestsAreRateLimitedWhileLocalChecksContinue() {
        Device device = new Device() {
            public AgentEngine.Observation observe() { return new AgentEngine.Observation("o" + ++observations, "page" + observations, "{}", null); }
            public boolean hasMeaningfulChange(AgentEngine.Observation o) { return true; }
        };
        AgentContinuousOptions options = new AgentContinuousOptions(); AtomicLong clock = new AtomicLong();
        options.idleModelIntervalMs = 15000; options.pollMs = 1000; options.nowMs = clock::get;
        options.timing = clock::addAndGet; AtomicInteger calls = new AtomicInteger();
        AgentEngine.Result result = new AgentEngine().run("wait", 2, () -> 0, (task, observation, history) -> {
            int call = calls.incrementAndGet(); if (call == 2) assertTrue(clock.get() >= 15000);
            return action(call == 1 ? "wait_for_change" : "finish_task", observation);
        }, device, message -> {}, options);
        assertTrue(result.completed()); assertEquals(2, calls.get()); assertEquals(0, device.actions);
    }
    @Test public void unrelatedScreenChurnDoesNotWakeIdleModelOrSpamPhaseLogs() {
        Device device = new Device() {
            public boolean isFresh(AgentEngine.Observation o) { return false; }
            public boolean hasMeaningfulChange(AgentEngine.Observation o) { return false; }
        };
        AgentContinuousOptions options = new AgentContinuousOptions(); AtomicLong clock = new AtomicLong();
        options.nowMs = clock::get; options.timing = clock::addAndGet;
        AtomicInteger calls = new AtomicInteger(), phaseLogs = new AtomicInteger();
        AgentEngine.Result result = new AgentEngine().run("wait", 100, () -> {
            if (clock.get() >= 60000) throw new InterruptedException(); return 0;
        }, (task, observation, history) -> { calls.incrementAndGet(); return action("wait_for_change", observation); }, device,
                message -> { if (message.contains("观察界面") || message.contains("请求模型")) phaseLogs.incrementAndGet(); }, options);
        assertEquals("cancelled", result.status); assertEquals(1, calls.get()); assertEquals(0, phaseLogs.get());
        Thread.interrupted();
    }
}
