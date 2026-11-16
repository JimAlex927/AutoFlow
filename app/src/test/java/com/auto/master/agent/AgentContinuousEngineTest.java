package com.auto.master.agent;

import org.junit.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public class AgentContinuousEngineTest {
    private static class Device implements AgentEngine.Environment {
        int observations, actions, checks;
        boolean changed;
        public AgentEngine.Observation observe() {
            observations++;
            return new AgentEngine.Observation("o" + observations, changed ? "new" : "old", "{}", null);
        }
        public boolean isFresh(AgentEngine.Observation observation) { checks++; return !changed; }
        public boolean approve(AgentEngine.Action action) { return true; }
        public String execute(AgentEngine.Action action, AgentEngine.Observation observation) throws Exception {
            actions++;
            return "accepted, inspect next observation";
        }
    }
    private AgentEngine.Action action(String tool, AgentEngine.Observation observation) {
        AgentEngine.Action action = new AgentEngine.Action();
        action.tool = tool; action.observation_id = observation.id;
        action.x = .5; action.y = .5;
        action.memory = "Processed message #1; do not reply again; outgoing result checked.";
        return action;
    }
    private AgentContinuousOptions options() {
        AgentContinuousOptions options = new AgentContinuousOptions();
        options.timing = millis -> {};
        options.pollMs = 1000;
        return options;
    }
    @Test public void finishEndsRoundAndWaitsWithoutSpendingModelBudget() {
        Device device = new Device();
        AgentContinuousOptions options = options();
        AtomicInteger sleeps = new AtomicInteger(), calls = new AtomicInteger();
        List<AgentEngine.StepEvent> events = new ArrayList<>();
        options.timing = millis -> { if (sleeps.incrementAndGet() == 30) device.changed = true; };
        AgentEngine.Result result = new AgentEngine().run("stay until done", 2, () -> 0,
                (task, observation, history) -> action(calls.incrementAndGet() == 1 ? "finish" : "finish_task", observation),
                device, new AgentEngine.Events() {
                    public void emit(String message) {}
                    public void onStep(AgentEngine.StepEvent event) { events.add(event); }
                }, options);
        assertTrue(result.completed());
        assertEquals(2, calls.get());
        assertEquals(2, result.steps);
        assertEquals(0, device.actions);
        assertEquals(1, options.state.rounds);
        assertTrue(events.stream().anyMatch(e -> "waiting".equals(e.state)));
    }
    @Test public void idleStopsPromptlyWithoutRepeatedModelCalls() {
        Device device = new Device();
        AgentContinuousOptions options = options();
        AtomicInteger sleeps = new AtomicInteger(), calls = new AtomicInteger();
        options.timing = millis -> sleeps.incrementAndGet();
        AgentEngine.Result result = new AgentEngine().run("wait", 100, () -> {
            if (sleeps.get() >= 35) throw new InterruptedException(); return 0;
        }, (task, observation, history) -> { calls.incrementAndGet(); return action("wait_for_change", observation); },
                device, message -> {}, options);
        assertEquals("cancelled", result.status);
        assertEquals(1, calls.get());
        assertEquals(0, device.actions);
        Thread.interrupted();
    }
    @Test public void resumedMemoryIsPassedButNoSavedActionIsReplayed() {
        Device device = new Device();
        AgentContinuousOptions options = options();
        options.state.memory = "Already replied to message #42";
        options.state.history.add("previous tool feedback");
        AgentEngine.Result result = new AgentEngine().run("resume", 1, () -> 0, (task, observation, history) -> {
            assertTrue(history.get(0).contains("#42"));
            assertTrue(history.get(1).contains("previous tool"));
            return action("finish_task", observation);
        }, device, message -> {}, options);
        assertTrue(result.completed());
        assertEquals(1, device.observations);
        assertEquals(0, device.actions);
    }
    @Test public void unresolvedPriorActionObservesAndContinuesWithoutHumanReset() {
        Device device = new Device();
        AgentContinuousOptions options = options(); options.state.pendingAction = true;
        AgentEngine.Result result = new AgentEngine().run("resume", 5, () -> 0,
                (task, observation, history) -> {
                    assertEquals(1, device.observations);
                    assertTrue(history.stream().anyMatch(s -> s.contains("标记本身不要求人工确认")));
                    return action("finish_task", observation);
                }, device, message -> {}, options);
        assertTrue(result.completed());
        assertEquals(1, device.observations);
        assertFalse(options.state.pendingAction);
        assertEquals(0, device.actions);
    }
    @Test public void interruptedLegacyNavigationResumesWithFreshObservationAndNoReplay() {
        for (String tool : new String[]{"back", "home", "swipe", "input_text", "launch_app"}) {
            Device device = new Device(); AgentContinuousOptions options = options();
            options.state.pendingAction = true; options.state.pendingTool = tool;
            options.state.memory = "keep my conversation memory";
            AgentEngine.Result result = new AgentEngine().run("resume", 1, () -> 0, (task, observation, history) -> {
                assertEquals(1, device.observations);
                assertTrue(history.stream().anyMatch(s -> s.contains("不要机械重放")));
                assertTrue(history.stream().anyMatch(s -> s.contains("keep my conversation memory")));
                return action("finish_task", observation);
            }, device, message -> {}, options);
            assertTrue(tool, result.completed());
            assertEquals(0, device.actions); assertFalse(options.state.pendingAction);
        }
    }
    @Test public void allPriorTapCategoriesResumeWithoutReplayingSavedAction() {
        for (String risk : new String[]{AgentRecoveryPolicy.OBSERVE, AgentRecoveryPolicy.REVIEW}) {
            Device device = new Device(); AgentContinuousOptions options = options();
            options.state.pendingAction = true; options.state.pendingTool = "tap"; options.state.pendingRisk = risk;
            AgentEngine.Result result = new AgentEngine().run("resume", 1, () -> 0,
                    (task, observation, history) -> action("finish_task", observation), device, message -> {}, options);
            assertEquals("completed", result.status);
            assertEquals(1, device.observations);
            assertEquals(0, device.actions);
        }
    }
    @Test public void priorSubmissionUncertaintyDoesNotBlockOrEraseMemory() {
        Device device = new Device(); AgentContinuousOptions options = options();
        options.state.pendingAction = true; options.state.pendingTool = "submission";
        options.state.pendingRisk = AgentRecoveryPolicy.REVIEW; options.state.memory = "preserve task context";
        options.state.waitingFingerprint = new String(new char[64]).replace('\0', 'a');
        AgentEngine.Result result = new AgentEngine().run("resume", 1, () -> 0, (task, observation, history) -> {
            assertTrue(history.stream().anyMatch(s -> s.contains("preserve task context")));
            assertEquals("", options.state.waitingFingerprint);
            return action("finish_task", observation);
        }, device, message -> {}, options);
        assertTrue(result.completed()); assertEquals(0, device.actions); assertEquals(1, device.observations);
    }
    @Test public void priorSubmissionAllowsANewlyPlannedActionWithoutReplayingTheOldOne() {
        Device device = new Device() {
            @Override public String execute(AgentEngine.Action a, AgentEngine.Observation o) throws Exception {
                assertEquals("home", a.tool); assertEquals("o1", a.observation_id);
                return super.execute(a, o);
            }
        };
        AgentContinuousOptions options = options(); options.state.pendingAction = true;
        options.state.pendingTool = "submission"; options.state.pendingRisk = AgentRecoveryPolicy.REVIEW;
        AtomicInteger calls = new AtomicInteger();
        AgentEngine.Result result = new AgentEngine().run("resume", 2, () -> 0,
                (task, observation, history) -> action(calls.incrementAndGet() == 1 ? "home" : "finish_task", observation),
                device, message -> {}, options);
        assertTrue(result.completed()); assertEquals(1, device.actions); assertEquals(2, calls.get());
    }
    @Test public void intentIsDurableBeforeExecuteAndUnknownFailureCannotReplay() {
        AgentContinuousOptions options = options();
        AtomicInteger pendingWrites = new AtomicInteger();
        options.checkpoint = state -> { if (state.pendingAction) pendingWrites.incrementAndGet(); };
        Device device = new Device() {
            public String execute(AgentEngine.Action action, AgentEngine.Observation observation) throws Exception {
                actions++;
                assertTrue(options.state.pendingAction);
                assertTrue(pendingWrites.get() > 0);
                throw new AgentEngine.AgentFailure("unknown outcome");
            }
        };
        AgentEngine.Result result = new AgentEngine().run("tap", 5, () -> 0,
                (task, observation, history) -> action("tap", observation), device, message -> {}, options);
        assertEquals("failed", result.status);
        assertEquals(1, device.actions);
        assertTrue(options.state.pendingAction);
    }
    @Test public void failedCheckpointPreventsSideEffect() {
        Device device = new Device(); AgentContinuousOptions options = options();
        options.checkpoint = state -> { if (state.pendingAction) throw new Exception("disk full"); };
        AgentEngine.Result result = new AgentEngine().run("tap", 5, () -> 0,
                (task, observation, history) -> action("tap", observation), device, message -> {}, options);
        assertEquals("failed", result.status);
        assertEquals(0, device.actions);
        assertTrue(result.error.contains("检查点保存失败"));
    }
    @Test public void modelTimeoutRetriesOnlyPlanningWithFreshObservations() {
        Device device = new Device(); AgentContinuousOptions options = options();
        AtomicInteger calls = new AtomicInteger();
        AgentEngine.Result result = new AgentEngine().run("read", 4, () -> 0, (task, observation, history) -> {
            if (calls.incrementAndGet() < 4) throw new AgentEngine.RetryableModelFailure("temporary");
            return action("finish_task", observation);
        }, device, message -> {}, options);
        assertTrue(result.completed());
        assertEquals(4, device.observations);
        assertEquals(0, device.actions);
    }
    @Test public void modelRetryBudgetIsBoundedAndAuthErrorsAreNotRetried() {
        for (boolean retryable : new boolean[]{false, true}) {
            Device device = new Device(); AgentContinuousOptions options = options();
            AtomicInteger calls = new AtomicInteger();
            AgentEngine.Result result = new AgentEngine().run("read", 100, () -> 0, (task, observation, history) -> {
                calls.incrementAndGet();
                if (retryable) throw new AgentEngine.RetryableModelFailure("temporary");
                throw new AgentEngine.AgentFailure("HTTP 401");
            }, device, message -> {}, options);
            assertEquals("failed", result.status);
            assertEquals(retryable ? 4 : 1, calls.get());
            assertEquals(0, device.actions);
        }
    }
    @Test public void oneShotRetriesTransientModelErrorsButDoesNotAcceptContinuousTools() {
        Device device = new Device(); AtomicInteger calls = new AtomicInteger();
        AgentEngine.Result result = new AgentEngine().run("read", 10, () -> 0, (task, observation, history) -> {
            calls.incrementAndGet(); throw new AgentEngine.RetryableModelFailure("temporary");
        }, device, message -> {});
        assertEquals(4, calls.get()); assertEquals(3, result.recoveries); assertEquals("failed", result.status);
        result = new AgentEngine().run("read", 3, () -> 0,
                (task, observation, history) -> action("finish_task", observation), device, message -> {});
        assertFalse(result.completed()); assertEquals(0, device.actions);
    }
    @Test public void idleRequiresSummarySoProcessedMessagesAreNotSilentlyForgotten() {
        Device device = new Device();
        AgentEngine.Result result = new AgentEngine().run("read", 10, () -> 0, (task, observation, history) -> {
            AgentEngine.Action a = action("finish", observation); a.memory = null; return a;
        }, device, message -> {}, options());
        assertEquals("failed", result.status);
        assertEquals(3, result.steps);
        assertTrue(result.error.contains("memory"));
    }
    @Test public void uncertainSendHandoffRemainsBlockedAcrossResume() {
        Device device = new Device(); AgentContinuousOptions options = options();
        AgentEngine.Result result = new AgentEngine().run("send", 3, () -> 0, (task, observation, history) -> {
            AgentEngine.Action a = action("request_user", observation); a.reason_code = "send_outcome_uncertain"; return a;
        }, device, message -> {}, options);
        assertEquals("needs_user", result.status);
        assertTrue(options.state.pendingAction);
    }
    @Test public void checkpointMemoryAndHistoryStayBounded() {
        AgentContinuousState state = new AgentContinuousState();
        state.memory = new String(new char[9000]).replace('\0', 'm');
        for (int i = 0; i < 100; i++) state.history.add(new String(new char[5000]).replace('\0', 'h'));
        state.normalize();
        assertEquals(4000, state.memory.length());
        assertEquals(12, state.history.size());
        assertTrue(state.history.stream().allMatch(s -> s.length() <= 1200));
    }
    @Test public void checkpointDefinitionCanonicalizesGsonNumericRepresentations() {
        java.util.Map<String, Object> ints = new java.util.HashMap<>(), doubles = new java.util.HashMap<>();
        ints.put("AGENT_MAX_STEPS", 300); doubles.put("AGENT_MAX_STEPS", 300.0);
        assertEquals(AgentContinuousStore.definition(ints), AgentContinuousStore.definition(doubles));
    }
    @Test public void increasingBudgetsKeepsMemoryButChangedTaskOrAuthorizationDoesNot() {
        java.util.Map<String, Object> input = new java.util.HashMap<>();
        input.put("AGENT_PROMPT", "target conversation A");
        input.put("AGENT_MAX_STEPS", 300);
        String memoryDefinition = AgentContinuousStore.memoryDefinition(input);
        String authorization = AgentContinuousStore.definition(input);
        input.put("AGENT_MAX_STEPS", 900);
        input.put("AGENT_POLL_SECONDS", 10);
        input.put("AGENT_RESUME", true);
        assertEquals(memoryDefinition, AgentContinuousStore.memoryDefinition(input));
        assertNotEquals(authorization, AgentContinuousStore.definition(input));
        input.put("AGENT_PROMPT", "target conversation B");
        assertNotEquals(memoryDefinition, AgentContinuousStore.memoryDefinition(input));
    }
    @Test public void restartingIdleOnSameScreenDoesNotReprocessOldMessages() {
        Device device = new Device(); AgentContinuousOptions options = options();
        AtomicInteger sleeps = new AtomicInteger();
        options.timing = millis -> sleeps.incrementAndGet();
        new AgentEngine().run("wait", 5, () -> {
            if (sleeps.get() >= 15) throw new InterruptedException(); return 0;
        }, (task, observation, history) -> {
            return action("wait_for_change", observation);
        }, device, message -> {}, options);
        Thread.interrupted();
        assertFalse(options.state.waitingFingerprint.isEmpty());
        sleeps.set(0);
        options.timing = millis -> { if (sleeps.incrementAndGet() >= 20) device.changed = true; };
        AtomicInteger calls = new AtomicInteger();
        AgentEngine.Result result = new AgentEngine().run("resume", 1, () -> 0, (task, observation, history) -> {
            assertTrue(device.changed);
            calls.incrementAndGet();
            return action("finish_task", observation);
        }, device, message -> {}, options);
        assertTrue(result.completed());
        assertEquals(1, calls.get());
    }
    @Test public void postActionObservationAndValidResponseResolvePendingIntent() {
        Device device = new Device(); AgentContinuousOptions options = options();
        AtomicInteger calls = new AtomicInteger();
        AgentEngine.Result result = new AgentEngine().run("tap then inspect", 2, () -> 0,
                (task, observation, history) -> action(calls.incrementAndGet() == 1 ? "tap" : "finish_task", observation),
                device, message -> {}, options);
        assertTrue(result.completed());
        assertEquals(1, device.actions);
        assertEquals(2, device.observations);
        assertFalse(options.state.pendingAction);
    }
}
