package com.auto.master.agent;

import com.google.gson.JsonObject;
import org.junit.Test;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

public class AgentEngineTest {
    private static class Device implements AgentEngine.Environment {
        int observations, actions, approvals, freshnessChecks;
        boolean fresh = true, allow = true;
        @Override public AgentEngine.Observation observe() {
            return new AgentEngine.Observation("o" + (++observations), "screen", "description", null);
        }
        @Override public boolean isFresh(AgentEngine.Observation observation) { freshnessChecks++; return fresh; }
        @Override public boolean approve(AgentEngine.Action action) { approvals++; return allow; }
        @Override public String execute(AgentEngine.Action action, AgentEngine.Observation observation) {
            actions++;
            return "accepted";
        }
    }
    private static AgentEngine.Action action(String tool, AgentEngine.Observation o) {
        AgentEngine.Action result = new AgentEngine.Action();
        result.tool = tool;
        result.observation_id = o.id;
        result.x = 0.5;
        result.y = 0.5;
        result.summary = "done";
        return result;
    }
    private AgentEngine.Result run(Device device, int steps, AgentEngine.Control control, AgentEngine.Model model) {
        return new AgentEngine().run("test", steps, control, model, device, event -> {});
    }
    @Test public void operatesThenObservesAgainAndReturnsStructuredResult() {
        Device d = new Device();
        AgentEngine.Result result = run(d, 3, () -> 0, (task, observation, history) -> {
            AgentEngine.Action a = action(history.isEmpty() ? "tap" : "finish", observation);
            a.result = new JsonObject(); a.result.addProperty("title", "found");
            return a;
        });
        assertTrue(result.completed());
        assertEquals("model_reported", result.completionSource);
        assertEquals("found", result.data.get("title").getAsString());
        assertEquals(2, d.observations);
        assertEquals(1, d.actions);
        assertEquals(1, d.approvals);
    }
    @Test public void rejectsUnknownToolWithoutExecuting() {
        Device d = new Device();
        AgentEngine.Result r = run(d, 8, () -> 0, (t, o, h) -> action("shell", o));
        assertFalse(r.completed()); assertEquals(0, d.actions); assertEquals(3, r.steps);
    }
    @Test public void rejectsExpiredObservationIds() {
        Device d = new Device();
        AgentEngine.Result r = run(d, 3, () -> 0, (t, o, h) -> {
            AgentEngine.Action a = action("tap", o); a.observation_id = "old"; return a;
        });
        assertFalse(r.completed()); assertEquals(0, d.approvals);
    }
    @Test public void rejectsNaNAndOutOfRangeCoordinates() {
        Device d = new Device();
        run(d, 3, () -> 0, (t, o, h) -> { AgentEngine.Action a = action("tap", o); a.x = Double.NaN; return a; });
        assertEquals(0, d.actions);
        run(d, 3, () -> 0, (t, o, h) -> { AgentEngine.Action a = action("swipe", o); a.end_x = 1.1; a.end_y = 0.1; return a; });
        assertEquals(0, d.actions);
    }
    @Test public void deniedApprovalTerminatesWithoutSideEffects() {
        Device d = new Device(); d.allow = false;
        AgentEngine.Result r = run(d, 5, () -> 0, (t, o, h) -> action("tap", o));
        assertEquals("cancelled", r.status); assertEquals(0, d.actions); assertEquals(1, d.approvals);
    }
    @Test public void changingScreenDoesNotDiscardFinishBasedOnTheCurrentObservation() {
        Device d = new Device(); d.fresh = false;
        AgentEngine.Result r = run(d, 2, () -> 0, (t, o, h) -> action("finish", o));
        assertTrue(r.completed());
        assertEquals("model_reported", r.completionSource);
        assertEquals(1, r.steps);
        assertEquals(1, d.observations);
        assertEquals(0, d.freshnessChecks);
        assertEquals(0, d.actions);
        assertEquals(0, d.approvals);
    }
    @Test public void pauseDuringModelRequestDiscardsLateResponse() {
        Device d = new Device(); AtomicLong revision = new AtomicLong();
        AgentEngine.Result r = run(d, 2, revision::get, (t, o, h) -> {
            if (d.observations == 1) { revision.incrementAndGet(); return action("tap", o); }
            return action("finish", o);
        });
        assertTrue(r.completed()); assertEquals(0, d.actions); assertEquals(2, d.observations);
    }
    @Test public void pauseDuringApprovalInvalidatesAction() {
        AtomicLong revision = new AtomicLong();
        Device d = new Device() {
            @Override public boolean approve(AgentEngine.Action a) { revision.incrementAndGet(); return true; }
        };
        AgentEngine.Result r = run(d, 1, revision::get, (t, o, h) -> action("tap", o));
        assertFalse(r.completed()); assertEquals(0, d.actions);
    }
    @Test public void stopAfterModelResponsePreventsAction() {
        Device d = new Device(); AtomicInteger calls = new AtomicInteger();
        AgentEngine.Result r = run(d, 2, () -> {
            if (calls.incrementAndGet() > 1) throw new InterruptedException(); return 0;
        }, (t, o, h) -> action("tap", o));
        assertEquals("cancelled", r.status); assertEquals(0, d.actions);
        Thread.interrupted();
    }
    @Test public void respectsMaximumStepsAndStopsRepeatingActions() {
        Device d = new Device();
        AgentEngine.Result r = run(d, 2, () -> 0, (t, o, h) -> action("tap", o));
        assertFalse(r.completed()); assertEquals(2, d.actions);
        Device repeat = new Device();
        r = run(repeat, 20, () -> 0, (t, o, h) -> action("tap", o));
        assertFalse(r.completed()); assertEquals(4, repeat.actions);
    }
    @Test public void unknownActionOutcomeIsNotAutomaticallyReplayed() {
        Device d = new Device() {
            @Override public String execute(AgentEngine.Action a, AgentEngine.Observation o) throws RuntimeException {
                actions++; throw new RuntimeException("network secret value");
            }
        };
        AgentEngine.Result r = run(d, 10, () -> 0, (t, o, h) -> action("tap", o));
        assertEquals(1, d.actions); assertFalse(r.error.contains("secret"));
    }
    @Test public void requestUserReturnsWithoutExecuting() {
        Device d = new Device();
        AgentEngine.Result r = run(d, 3, () -> 0, (t, o, h) -> action("request_user", o));
        assertEquals("needs_user", r.status); assertEquals(0, d.approvals);
    }
    @Test public void changedPageDuringApprovalDoesNotPreventExecution() {
        Device d = new Device() {
            @Override public boolean approve(AgentEngine.Action a) { fresh = false; return true; }
        };
        AgentEngine.Result r = run(d, 1, () -> 0, (t, o, h) -> action("tap", o));
        assertFalse(r.completed()); assertEquals(1, d.actions); assertEquals(0, d.freshnessChecks);
    }
    @Test public void legitimateTapsOnChangingPagesDoNotTriggerRepeatDetection() {
        Device d = new Device() {
            @Override public AgentEngine.Observation observe() {
                int index = ++observations;
                return new AgentEngine.Observation("o" + index, "page" + index, "description", null);
            }
        };
        AgentEngine.Result r = run(d, 7, () -> 0,
                (t, o, h) -> action(d.observations == 6 ? "finish" : "tap", o));
        assertTrue(r.completed()); assertEquals(5, d.actions);
    }

    @Test public void tenSecondWaitPublishesTemporaryStepParametersAndCompletion() {
        List<AgentEngine.StepEvent> events = new ArrayList<>();
        Device d = new Device();
        AgentEngine.Result result = new AgentEngine().run("wait ten seconds", 3, () -> 0, (t, o, h) -> {
            AgentEngine.Action a = action(h.isEmpty() ? "wait" : "finish", o);
            if (h.isEmpty()) a.duration_ms = 10000;
            else assertTrue(h.get(0).contains("10000ms"));
            return a;
        }, d, new AgentEngine.Events() {
            public void emit(String message) {}
            public void onStep(AgentEngine.StepEvent event) { events.add(event); }
        });
        assertTrue(result.completed());
        AgentEngine.StepEvent running = events.stream().filter(e -> "running".equals(e.state)).findFirst().get();
        assertEquals("延时", running.label);
        assertEquals(10000, running.durationMs);
        assertEquals(1, running.index);
        assertTrue(running.logLine().contains("计划延时=10000ms"));
        AgentEngine.StepEvent completed = events.stream()
                .filter(e -> e.id.equals(running.id) && "completed".equals(e.state)).findFirst().get();
        assertTrue(completed.elapsedMs >= 0);
        assertNotEquals(running.id, events.get(events.size() - 1).id);
        assertEquals("observing", events.get(0).state);
        assertEquals("thinking", events.get(1).state);
    }

    @Test public void interruptionClosesTemporaryStepAndDoesNotReportSuccess() {
        List<AgentEngine.StepEvent> events = new ArrayList<>();
        boolean[] executed = {false};
        Device d = new Device() {
            @Override public String execute(AgentEngine.Action a, AgentEngine.Observation o) {
                executed[0] = true;
                return "done";
            }
        };
        AgentEngine.Result result = new AgentEngine().run("test", 3, () -> {
            if (executed[0]) throw new InterruptedException();
            return 0;
        }, (t, o, h) -> action("wait", o), d, new AgentEngine.Events() {
            public void emit(String message) {}
            public void onStep(AgentEngine.StepEvent event) { events.add(event); }
        });
        Thread.interrupted();
        assertEquals("cancelled", result.status);
        assertEquals("cancelled", events.get(events.size() - 1).state);
        assertFalse(events.stream().anyMatch(e -> "completed".equals(e.state)));
    }

    @Test public void executionFailureClosesTemporaryStepWithoutRetryingOrLoggingSecrets() {
        List<String> logs = new ArrayList<>();
        List<AgentEngine.StepEvent> events = new ArrayList<>();
        Device d = new Device() {
            @Override public String execute(AgentEngine.Action a, AgentEngine.Observation o) {
                actions++;
                throw new IllegalArgumentException("private transport payload");
            }
        };
        AgentEngine.Result result = new AgentEngine().run("test", 10, () -> 0, (t, o, h) -> {
            AgentEngine.Action a = action("input_text", o);
            a.element_id = "e1";
            a.text = "private input payload";
            return a;
        }, d, new AgentEngine.Events() {
            public void emit(String message) { logs.add(message); }
            public void onStep(AgentEngine.StepEvent event) { events.add(event); }
        });
        assertEquals(1, d.actions);
        assertEquals("failed", events.get(events.size() - 1).state);
        assertFalse(result.error.contains("private"));
        assertFalse(logs.toString().contains("private"));
        assertTrue(logs.toString().contains("控件=e1"));
        assertTrue(logs.toString().contains("输入字符数=21"));
    }

    @Test public void waitHasSeparateBoundAndDoesNotTripUnchangedPageRepeatGuard() {
        Device d = new Device();
        AgentEngine.Result result = run(d, 7, () -> 0, (t, o, h) -> {
            AgentEngine.Action a = action(d.actions == 5 ? "finish" : "wait", o);
            if ("wait".equals(a.tool)) a.duration_ms = 300000;
            return a;
        });
        assertTrue(result.completed());
        assertEquals(5, d.actions);
        AgentEngine.Action wait = action("wait", d.observe());
        wait.duration_ms = 300001;
        try { wait.validate(wait.observation_id); fail(); } catch (IllegalArgumentException expected) {}
        AgentEngine.Action swipe = action("swipe", d.observe());
        swipe.end_x = 0.5; swipe.end_y = 0.7; swipe.duration_ms = 10000;
        try { swipe.validate(swipe.observation_id); fail(); } catch (IllegalArgumentException expected) {}
    }

    @Test public void homeAndBackAreCoordinateFreeAndHaveDifferentDescriptions() {
        AgentEngine.Observation o = new AgentEngine.Observation("o", "screen", "test", null);
        AgentEngine.Action home = new AgentEngine.Action();
        home.tool = "home"; home.observation_id = o.id;
        home.validate(o.id);
        assertTrue(home.description().contains("手机桌面"));
        assertFalse(home.description().contains("null"));
        AgentEngine.Action back = new AgentEngine.Action();
        back.tool = "back"; back.observation_id = o.id;
        back.validate(o.id);
        assertTrue(back.description().contains("上一页"));
        assertFalse(back.description().contains("null"));
        Device d = new Device();
        assertTrue(run(d, 3, () -> 0, (t, obs, h) -> action(h.isEmpty() ? "home" : "finish", obs)).completed());
        assertEquals(1, d.actions);
    }

    @Test public void unattendedModeDoesNotShowApprovalStageOrRequirePageFreshness() {
        List<AgentEngine.StepEvent> events = new ArrayList<>();
        Device d = new Device() {
            @Override public boolean requiresApproval(AgentEngine.Action a) { return false; }
        };
        AgentEngine.Result result = new AgentEngine().run("test", 3, () -> 0,
                (t, o, h) -> action(h.isEmpty() ? "tap" : "finish", o), d, new AgentEngine.Events() {
                    public void emit(String message) {}
                    public void onStep(AgentEngine.StepEvent event) { events.add(event); }
                });
        assertTrue(result.completed());
        assertEquals(1, d.actions);
        assertFalse(events.stream().anyMatch(e -> "approval".equals(e.state)));
        d.fresh = false;
        assertFalse(run(d, 1, () -> 0, (t, o, h) -> action("tap", o)).completed());
        assertEquals(2, d.actions);
        assertEquals(0, d.freshnessChecks);
    }

    @Test public void noNavigationChangeIsVisibleInLogsAndModelFeedback() {
        List<String> logs = new ArrayList<>();
        Device d = new Device() {
            @Override public String execute(AgentEngine.Action a, AgentEngine.Observation o) {
                actions++;
                return "系统已接受 back，但 2000ms 内未观察到界面变化；不能据此判定成功";
            }
        };
        AgentEngine.Result result = new AgentEngine().run("test", 3, () -> 0, (t, o, h) -> {
            if (!h.isEmpty()) assertTrue(h.get(0).contains("不能据此判定成功"));
            return action(h.isEmpty() ? "back" : "request_user", o);
        }, d, logs::add);
        assertEquals("needs_user", result.status);
        assertTrue(logs.toString().contains("导航反馈"));
        assertTrue(logs.toString().contains("未观察到界面变化"));
        assertEquals(1, d.actions);
    }

    @Test public void invalidatedObservationIsRecapturedWithoutCallingModelOnMismatchedData() {
        AtomicInteger observations = new AtomicInteger(), decisions = new AtomicInteger();
        AgentEngine.Environment environment = new AgentEngine.Environment() {
            public AgentEngine.Observation observe() throws Exception {
                if (observations.incrementAndGet() == 1) throw new AgentEngine.ObservationInvalidated();
                return new AgentEngine.Observation("o2", "new screen", "test", null);
            }
            public boolean isFresh(AgentEngine.Observation o) { return true; }
            public boolean approve(AgentEngine.Action a) { fail("No side effects expected"); return false; }
            public String execute(AgentEngine.Action a, AgentEngine.Observation o) { fail(); return ""; }
        };
        AgentEngine.Result result = new AgentEngine().run("test", 3, () -> 0, (t, o, h) -> {
            decisions.incrementAndGet();
            assertEquals("o2", o.id);
            return action("finish", o);
        }, environment, event -> {});
        assertTrue(result.completed());
        assertEquals(2, observations.get());
        assertEquals(1, decisions.get());
    }

    @Test public void changingScreenDoesNotBlockRequestingHumanHelp() {
        Device d = new Device(); d.fresh = false;
        AgentEngine.Result result = run(d, 5, () -> 0, (t, o, h) -> action("request_user", o));
        assertEquals("needs_user", result.status);
        assertEquals(1, result.steps);
        assertEquals(0, d.freshnessChecks);
        assertEquals(0, d.actions);
    }

    @Test public void terminalResultsDoNotNeedAnotherScreenshotOrDeviceApproval() {
        Device d = new Device() {
            @Override public boolean isFresh(AgentEngine.Observation o) { throw new AssertionError("Terminal response must not capture again"); }
        };
        assertTrue(run(d, 3, () -> 0, (t, o, h) -> action("finish", o)).completed());
        assertEquals("needs_user", run(d, 3, () -> 0, (t, o, h) -> action("request_user", o)).status);
        assertEquals(0, d.approvals);
    }

    @Test public void expiredObservationIdsCannotFinishOrRequestHelpAsCurrentResults() {
        for (String tool : new String[]{"finish", "request_user"}) {
            Device d = new Device();
            AgentEngine.Result result = run(d, 3, () -> 0, (t, o, h) -> {
                AgentEngine.Action a = action(tool, o); a.observation_id = "expired"; return a;
            });
            assertEquals("failed", result.status);
            assertEquals(0, d.actions);
        }
    }

    @Test public void pausedTerminalResponseIsDiscardedBeforeItCanFinish() {
        Device d = new Device(); AtomicLong revision = new AtomicLong();
        AgentEngine.Result result = run(d, 2, revision::get, (t, o, h) -> {
            if (d.observations == 1) { revision.incrementAndGet(); return action("finish", o); }
            return action("request_user", o);
        });
        assertEquals("needs_user", result.status);
        assertEquals(2, d.observations);
        assertEquals(0, d.actions);
    }

    @Test public void stopStillDiscardsTerminalResponses() {
        for (String tool : new String[]{"finish", "request_user"}) {
            Device d = new Device(); AtomicInteger checkpoints = new AtomicInteger();
            AgentEngine.Result result = run(d, 3, () -> {
                if (checkpoints.incrementAndGet() > 1) throw new InterruptedException();
                return 0;
            }, (t, o, h) -> action(tool, o));
            Thread.interrupted();
            assertEquals("cancelled", result.status);
            assertEquals(0, d.actions);
        }
    }

    @Test public void aChangingScreenDoesNotDiscardActionsOrImplyTaskSuccess() {
        Device d = new Device(); d.fresh = false;
        AgentEngine.Result result = run(d, 3, () -> 0, (t, o, h) -> action("tap", o));
        assertFalse(result.completed());
        assertEquals(3, d.actions);
        assertEquals(0, d.freshnessChecks);
    }

    @Test public void executedActionFeedbackReachesModelWithoutAnyPageFreshnessCheck() {
        Device d = new Device(); d.fresh = false;
        List<String> logs = new ArrayList<>();
        AgentEngine.Result result = new AgentEngine().run("open app and enter target shop", 10, () -> 0,
                (t, o, h) -> {
                    if (h.isEmpty()) return action("tap", o);
                    assertTrue(h.get(0).contains("tool=tap"));
                    assertTrue(h.get(0).contains("accepted"));
                    return action("finish", o);
                }, d, logs::add);
        assertTrue(result.completed());
        assertEquals(2, d.observations);
        assertEquals(0, d.freshnessChecks);
        assertEquals(1, d.actions);
        assertTrue(logs.toString().contains("tool=finish"));
        assertTrue(logs.toString().contains("tool=tap"));
        assertFalse(logs.toString().contains("Agent 模型决策"));
    }
    @Test public void everyDeviceToolDispatchesWithoutWholePageComparison() {
        for (String tool : new String[]{"tap", "long_press", "swipe", "input_text", "back", "home", "launch_app", "wait"}) {
            Device device = new Device() {
                @Override public boolean isFresh(AgentEngine.Observation o) { throw new AssertionError("No execution-time frame comparison"); }
            };
            AgentEngine.Result result = run(device, 2, () -> 0, (task, observation, history) -> {
                AgentEngine.Action a = action(history.isEmpty() ? tool : "finish", observation);
                if ("swipe".equals(a.tool)) { a.end_x = .6; a.end_y = .7; }
                if ("input_text".equals(a.tool)) { a.element_id = "e1"; a.text = "synthetic test"; }
                if ("launch_app".equals(a.tool)) a.package_name = "test.app";
                return a;
            });
            assertTrue(tool, result.completed()); assertEquals(tool, 1, device.actions);
        }
    }

    @Test public void requestUserLogsConcreteReasonWithoutEchoingKnownInputText() {
        Device d = new Device(); List<String> logs = new ArrayList<>();
        AgentEngine.Result result = new AgentEngine().run("mock only", 3, () -> 0, (t, o, h) -> {
            AgentEngine.Action a = action(h.isEmpty() ? "input_text" : "request_user", o);
            if (h.isEmpty()) { a.element_id = "e1"; a.text = "private message body"; }
            else { a.reason_code = "recipient_ambiguous"; a.summary = "无法确认对象，未发送 private message body"; }
            return a;
        }, d, logs::add);
        assertEquals("needs_user", result.status);
        assertEquals("recipient_ambiguous", result.reasonCode);
        assertTrue(logs.toString().contains("无法确认对象"));
        assertTrue(logs.toString().contains("reason_code=recipient_ambiguous"));
        assertFalse(logs.toString().contains("private message body"));
    }

    @Test public void requestUserWithNoReasonReportsThatItIsMissing() {
        Device d = new Device(); List<String> logs = new ArrayList<>();
        AgentEngine.Result result = new AgentEngine().run("mock", 2, () -> 0, (t, o, h) -> {
            AgentEngine.Action a = action("request_user", o); a.summary = null; return a;
        }, d, logs::add);
        assertEquals("unspecified", result.reasonCode);
        assertTrue(logs.toString().contains("模型未提供具体原因"));
    }

    @Test public void clickStepCompletionDoesNotClaimThatTheGoalWasAchieved() {
        AgentEngine.Action tap = new AgentEngine.Action(); tap.tool = "tap";
        AgentEngine.StepEvent event = new AgentEngine.StepEvent("test", 1, 2, tap, "completed", 123);
        assertTrue(event.stateLabel().contains("请求已执行"));
        assertTrue(event.stateLabel().contains("目标另行核验"));
    }

    @Test public void repeatedEnterBackCycleStopsBeforeAnotherBackInsteadOfUsingAllSteps() {
        Device device = new Device();
        AgentEngine.Result result = run(device, 30, () -> 0,
                (t, o, h) -> action(device.actions % 2 == 0 ? "tap" : "back", o));
        assertEquals("needs_user", result.status);
        assertEquals("navigation_loop", result.reasonCode);
        assertEquals(5, device.actions);
        assertFalse(result.completed());
    }

    @Test public void missingFocusedInputChannelCanExplainHandoffWithoutReplayingInput() {
        Device device = new Device() {
            @Override public String execute(AgentEngine.Action a, AgentEngine.Observation o) throws RuntimeException {
                actions++;
                return "not used";
            }
        };
        List<String> logs = new ArrayList<>();
        AgentEngine.Environment unavailable = new AgentEngine.Environment() {
            public AgentEngine.Observation observe() { return device.observe(); }
            public boolean isFresh(AgentEngine.Observation o) { return true; }
            public boolean approve(AgentEngine.Action a) { return true; }
            public String execute(AgentEngine.Action a, AgentEngine.Observation o) throws Exception {
                device.actions++;
                throw new AgentEngine.HandoffRequired("focused_input_unavailable", "无焦点输入通道，未提交");
            }
        };
        AgentEngine.Result result = new AgentEngine().run("test", 30, () -> 0, (t, o, h) -> {
            AgentEngine.Action a = action("input_text", o); a.target = "focused"; a.text = "private body"; return a;
        }, unavailable, logs::add);
        assertEquals("needs_user", result.status);
        assertEquals("focused_input_unavailable", result.reasonCode);
        assertEquals(1, device.actions);
        assertTrue(logs.toString().contains("未提交"));
        assertFalse(logs.toString().contains("private body"));
    }
}
