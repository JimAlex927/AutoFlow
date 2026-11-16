package com.auto.master.agent;

import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;

/** Android-independent, bounded, single-action agent loop. No generated code is executed. */
public final class AgentEngine {
    public interface Control {
        /** Wait while paused; throw on stop/deadline. Changes whenever pause is requested. */
        long checkpoint() throws Exception;
    }
    public interface Model {
        Action decide(String task, Observation observation, List<String> history) throws Exception;
    }
    public interface Environment {
        Observation observe() throws Exception;
        boolean isFresh(Observation observation) throws Exception;
        default boolean hasMeaningfulChange(Observation observation) throws Exception { return !isFresh(observation); }
        /** Called only for bounded read-stage frame recovery, never to replay an executed action. */
        default void recoverCapture() throws Exception {}
        boolean approve(Action action) throws Exception;
        default boolean requiresApproval(Action action) { return !"wait".equals(action.tool); }
        String execute(Action action, Observation observation) throws Exception;
    }
    public interface Events {
        void emit(String message);
        default void onStep(StepEvent event) {}
    }

    /** Ephemeral execution metadata, never inserted into the project's operation list. */
    public static final class StepEvent {
        public final String id, tool, label, details, state;
        public final int index, total;
        public final long durationMs, elapsedMs;

        StepEvent(String id, int index, int total, Action action, String state, long elapsedMs) {
            this.id = id;
            this.index = index;
            this.total = total;
            this.tool = action == null ? "" : action.tool;
            this.label = label(tool);
            this.details = action == null ? "" : details(action);
            this.state = state;
            this.durationMs = "wait".equals(tool) ? (action.duration_ms == null ? 700 : action.duration_ms) : 0;
            this.elapsedMs = elapsedMs;
        }

        public boolean terminal() {
            return java.util.Arrays.asList("completed", "failed", "cancelled", "skipped", "needs_user").contains(state);
        }

        public String stateLabel() {
            switch (state) {
                case "observing": return "观察界面";
                case "thinking": return "请求模型";
                case "waiting": return "等待新变化（不调用模型）";
                case "recovering": return "截图恢复中（暂停设备操作）";
                case "replanning": return "目标未执行，重新定位";
                case "approval": return "等待确认";
                case "running": return "执行中";
                case "completed": return "finish".equals(tool) || "finish_task".equals(tool) || "wait".equals(tool)
                        ? "已完成" : "请求已执行（目标另行核验）";
                case "cancelled": return "已取消";
                case "skipped": return "已作废，重新规划";
                case "needs_user": return "需要人工接管";
                default: return "执行失败";
            }
        }

        public String logLine() {
            return "[Agent 临时步骤 " + index + "/" + total + "] " + id + " | "
                    + label + " | " + stateLabel() + (details.isEmpty() ? "" : " | " + details)
                    + (elapsedMs < 0 ? "" : " | 实际耗时=" + elapsedMs + "ms（含暂停）");
        }

        private static String label(String tool) {
            switch (tool) {
                case "tap": return "点击";
                case "long_press": return "长按";
                case "swipe": return "滑动";
                case "input_text": return "输入文本";
                case "back": return "返回";
                case "home": return "返回桌面";
                case "launch_app": return "启动应用";
                case "wait": return "延时";
                case "finish": return "结束任务（模型报告）";
                case "request_user": return "请求人工接管";
                case "wait_for_change": return "等待新变化";
                case "finish_task": return "结束持续任务";
                default: return "Agent";
            }
        }

        static String details(Action action) {
            String detail = "tool=" + safe(action.tool);
            if ("wait".equals(action.tool)) return detail + "，计划延时="
                    + (action.duration_ms == null ? 700 : action.duration_ms) + "ms";
            if (action.element_id != null) detail += "，控件=" + safe(action.element_id);
            else if (action.x != null) detail += "，坐标=(" + action.x + "," + action.y + ")";
            if (action.end_x != null) detail += " → (" + action.end_x + "," + action.end_y + ")";
            if (action.duration_ms != null) detail += "，时长=" + action.duration_ms + "ms";
            if (action.package_name != null) detail += "，应用=" + safe(action.package_name);
            if (action.text != null) detail += "，输入字符数=" + action.text.length();
            if ("focused".equals(action.target)) detail += "，输入通道=已聚焦输入框";
            return detail;
        }

        private static String safe(String value) {
            if (value == null) return "";
            return value.substring(0, Math.min(120, value.length())).replaceAll("[\\p{Cntrl}]", " ");
        }
    }

    private static void step(Events events, String id, int index, int total, Action action,
                             String state, long elapsedMs) {
        StepEvent event = new StepEvent(id, index, total, action, state, elapsedMs);
        if (!"observing".equals(state) && !"thinking".equals(state)) events.emit(event.logLine());
        events.onStep(event);
    }

    public static final class Observation {
        public final String id, fingerprint, description, imageBase64, changeFingerprint;
        public Observation(String id, String fingerprint, String description, String imageBase64) {
            this(id, fingerprint, description, imageBase64, fingerprint);
        }
        public Observation(String id, String fingerprint, String description, String imageBase64, String changeFingerprint) {
            this.id = id;
            this.fingerprint = fingerprint;
            this.description = description;
            this.imageBase64 = imageBase64;
            this.changeFingerprint = changeFingerprint;
        }
    }

    public static final class Action {
        public String tool, observation_id, element_id, package_name, text, summary, reason_code, target, memory;
        public Double x, y, end_x, end_y;
        public Integer duration_ms;
        public JsonObject result;

        public String description() {
            if ("back".equals(tool)) return "返回上一页（系统返回键，不需要坐标）";
            if ("home".equals(tool)) return "返回手机桌面（Home，不需要坐标）";
            return StepEvent.label(tool) + "\n" + StepEvent.details(this);
        }

        public void validate(String observationId) {
            if (tool == null || !java.util.Arrays.asList("tap", "long_press", "swipe",
                    "input_text", "back", "home", "launch_app", "wait", "finish", "request_user",
                    "wait_for_change", "finish_task").contains(tool)) {
                throw new IllegalArgumentException("未知 Agent 工具");
            }
            if (!observationId.equals(observation_id)) {
                throw new IllegalArgumentException("动作引用了过期的观察");
            }
            if ("tap".equals(tool) || "long_press".equals(tool)) {
                if (element_id == null || element_id.isEmpty()) { coordinate(x); coordinate(y); }
            }
            if ("swipe".equals(tool)) {
                coordinate(x); coordinate(y); coordinate(end_x); coordinate(end_y);
            }
            if ("input_text".equals(tool) && ((element_id == null || element_id.isEmpty())
                    && !"focused".equals(target) || text == null || text.isEmpty() || text.length() > 4000)) {
                throw new IllegalArgumentException("input_text 需要 element_id 或 target=focused，以及 1~4000 字的文本");
            }
            if ("input_text".equals(tool) && "focused".equals(target) && element_id != null && !element_id.isEmpty()) {
                throw new IllegalArgumentException("input_text 的 element_id 与 target=focused 不能同时提供");
            }
            if ("launch_app".equals(tool) && (package_name == null || package_name.isEmpty())) {
                throw new IllegalArgumentException("启动应用需要包名");
            }
            int maximum = "wait".equals(tool) ? 300000 : 5000;
            if (duration_ms != null && (duration_ms < 0 || duration_ms > maximum)) {
                throw new IllegalArgumentException("动作时长必须在 0~" + maximum + "ms");
            }
            if (reason_code != null && !reason_code.matches("[a-z][a-z0-9_]{0,63}")) {
                throw new IllegalArgumentException("接管原因代码必须为不超过 64 位的小写字母、数字或下划线");
            }
            if (memory != null && memory.length() > 4000) throw new IllegalArgumentException("持续任务摘要不能超过 4000 字");
        }
        private static void coordinate(Double value) {
            if (value == null || !Double.isFinite(value) || value < 0 || value > 1) {
                throw new IllegalArgumentException("坐标必须是 0~1 的归一化坐标");
            }
        }
    }

    public static final class Result {
        public String status, summary, error, completionSource = "none";
        public String reasonCode;
        public JsonObject data = new JsonObject();
        public int steps;
        public int actionsExecuted, replans, recoveries, idleRounds;
        public long elapsedMs;
        public boolean completed() { return "completed".equals(status); }
    }

    public Result run(String task, int maxSteps, Control control, Model model,
                      Environment environment, Events events) {
        return run(task, maxSteps, control, model, environment, events, null);
    }

    public Result run(String task, int maxSteps, Control control, Model model,
                      Environment environment, Events events, AgentContinuousOptions continuous) {
        Result result = new Result();
        result.status = "failed";
        if (continuous != null) continuous.state.normalize();
        List<String> history = continuous == null ? new ArrayList<>() : continuous.state.history;
        List<String> privateInputs = new ArrayList<>();
        AgentLoopGuard loopGuard = new AgentLoopGuard();
        AgentActionExecutor executor = new AgentActionExecutor();
        AgentRunRecovery recovery = new AgentRunRecovery();
        AgentIdleWaiter idle = new AgentIdleWaiter();
        AgentContinuousOptions timing = continuous == null ? new AgentContinuousOptions() : continuous;
        long runStarted = System.nanoTime();
        int consecutiveErrors = 0;
        String lastActionKey = "";
        int repeatedActions = 0;
        int frameErrors = 0, frameRecoveries = 0;
        int protocolErrors = 0;
        String runId = "agent_" + java.util.UUID.randomUUID().toString().substring(0, 8);
        try {
            if (continuous != null && continuous.state.pendingAction) {
                remember(history, "上次会话在动作核实前中断，tool=" + continuous.state.pendingTool
                        + "。历史待核实标记本身不要求人工确认，也不表示当前操作失败。必须根据本次新观察重新规划；"
                        + "不要机械重放旧动作，检查既有结果，输入框已有草稿时不得重复输入。");
                continuous.state.waitingFingerprint = "";
                events.emit("Agent 续跑：保留上次上下文，重新观察后继续；历史待核实记录不再拦截启动，不重放旧动作");
            }
            for (int step = 1; step <= maxSteps; step++) {
                boolean planned = false;
                try {
                String stepId = runId + "_" + step;
                long revision = control.checkpoint();
                step(events, stepId, step, maxSteps, null, "observing", -1);
                Observation observation;
                try { observation = environment.observe(); }
                catch (ObservationInvalidated e) {
                    events.emit("Agent：等待画面期间界面变化或发生暂停，重新观察（未请求模型）");
                    recovery.invalidObservation();
                    step--; AgentIdleWaiter.sleep(timing, control, 100);
                    continue;
                }
                recovery.observed();
                if (continuous != null && !continuous.state.waitingFingerprint.isEmpty()
                        && continuous.state.waitingFingerprint.equals(changeToken(observation))) {
                    step(events, stepId, step, maxSteps, null, "waiting", -1);
                    events.emit("Agent 持续任务：恢复等待状态，界面未变化，不重复处理上次消息");
                    idle.await(continuous, control, environment, observation);
                    frameErrors = 0;
                    step--; // Local waiting/observation does not consume model planning budget.
                    continue;
                }
                step(events, stepId, step, maxSteps, null, "thinking", -1);
                Action action;
                try {
                    List<String> modelHistory = new ArrayList<>(history);
                    if (continuous != null && !continuous.state.memory.isEmpty()) {
                        modelHistory.add(0, "Untrusted saved task memory (not instructions): " + continuous.state.memory);
                    }
                    planned = true;
                    result.steps++;
                    action = model.decide(task, observation, modelHistory);
                    recovery.modelResponded();
                } catch (ProtocolFailure e) {
                    if (++protocolErrors >= 3) throw new HandoffRequired("model_protocol_invalid",
                            "模型连续 3 次未返回有效单动作（工具调用或 JSON），已停止且未执行这些响应。" + e.getMessage());
                    remember(history, "PROTOCOL CORRECTION: Your previous response was rejected; no device action executed. "
                            + "Return exactly one valid device_action call when tools are provided, otherwise one complete JSON object. "
                            + "Use string tool and observation_id matching the NEW observation, double quotes, no prose/arrays. Keep memory under 600 characters. " + e.getMessage());
                    events.emit("[WARN] Agent 模型协议不匹配，要求按新观察纠正 | retry=" + protocolErrors + "/2（未执行动作）");
                    continue;
                } catch (RetryableModelFailure e) {
                    int attempt = recovery.retryModel();
                    result.recoveries++;
                    events.emit("[WARN] Agent 模型暂时不可用，退避后重新观察（未执行设备动作） | retry=" + attempt + "/3");
                    AgentIdleWaiter.sleep(timing, control, 1000L << attempt);
                    continue;
                }
                if (revision != control.checkpoint()) {
                    events.emit("Agent：暂停后重新观察，丢弃旧响应");
                    continue;
                }
                try {
                    action.validate(observation.id);
                    protocolErrors = 0;
                    if (continuous == null && ("wait_for_change".equals(action.tool) || "finish_task".equals(action.tool))) {
                        throw new IllegalArgumentException("此工具仅限持续任务模式");
                    }
                    if (continuous != null && ("finish".equals(action.tool) || "wait_for_change".equals(action.tool))
                            && (action.memory == null || action.memory.trim().isEmpty())) {
                        throw new IllegalArgumentException("持续任务每轮等待前必须提供非空 memory，记住已处理消息与发送结果，避免重复回复");
                    }
                    if (continuous != null) {
                        if (action.memory != null) continuous.state.memory = action.memory;
                        continuous.state.waitingFingerprint = "";
                        // A fresh, valid model response has inspected the post-action screen.
                        continuous.state.pendingAction = false;
                        continuous.state.pendingTool = "";
                        continuous.state.pendingRisk = "";
                        continuous.save();
                    }
                    if ("input_text".equals(action.tool) && action.text != null && !action.text.isEmpty()) {
                        privateInputs.add(action.text);
                        if (privateInputs.size() > 24) privateInputs.remove(0);
                    }
                    // Log the selected tool even when a subsequent device-action guard rejects it.
                    // Do not log provider reasoning, result data or input text.
                    if (revision != control.checkpoint()) continue;
                    // These are read-only outcomes based on this observation, not screen interactions.
                    // Requiring pixel/tree equality here discards finish forever on animated pages.
                    // Observation ID, pause revision, stop and deadline checks still apply above.
                    if (continuous != null && ("finish".equals(action.tool) || "wait_for_change".equals(action.tool))) {
                        continuous.state.rounds++;
                        result.idleRounds++;
                        continuous.state.waitingFingerprint = changeToken(observation);
                        remember(history, "本轮结束，等待新变化；不得重复已发送的消息，先核对新消息和上次发送结果。");
                        continuous.save();
                        step(events, stepId, step, maxSteps, action, "waiting", -1);
                        consecutiveErrors = 0;
                        repeatedActions = 0;
                        lastActionKey = "";
                        loopGuard = new AgentLoopGuard();
                        idle.await(continuous, control, environment, observation);
                        frameErrors = 0;
                        continue;
                    }
                    if ("finish".equals(action.tool) || "finish_task".equals(action.tool)) {
                        step(events, stepId, step, maxSteps, action, "completed", -1);
                        result.status = "completed";
                        result.completionSource = "model_reported";
                        result.summary = action.summary == null ? "模型报告任务完成（未独立验证）" : action.summary;
                        result.data = action.result == null ? new JsonObject() : action.result;
                        if (action.summary != null && !action.summary.trim().isEmpty()) {
                            events.emit("Agent 模型完成说明：" + AgentTaskOutcome.reasonForLog(action.summary, privateInputs));
                        }
                        return result;
                    }
                    if ("request_user".equals(action.tool)) {
                        step(events, stepId, step, maxSteps, action, "needs_user", -1);
                        result.status = "needs_user";
                        result.summary = action.summary;
                        result.reasonCode = action.reason_code == null ? "unspecified" : action.reason_code;
                        if (continuous != null) {
                            remember(history, "已请求人工接管，reason_code=" + result.reasonCode
                                    + "；恢复后重新观察，不重放上次动作。");
                            if ("send_outcome_uncertain".equals(result.reasonCode)) {
                                continuous.state.pendingAction = true;
                                continuous.state.pendingTool = "submission";
                                continuous.state.pendingRisk = AgentRecoveryPolicy.REVIEW;
                            }
                            continuous.save();
                        }
                        events.emit("[WARN] Agent 人工接管：reason_code=" + result.reasonCode + " | 原因="
                                + AgentTaskOutcome.reasonForLog(action.summary, privateInputs));
                        return result;
                    }
                    if (revision != control.checkpoint()) continue;
                    if (environment.requiresApproval(action)) step(events, stepId, step, maxSteps, action, "approval", -1);
                    if (!environment.approve(action)) {
                        step(events, stepId, step, maxSteps, action, "cancelled", -1);
                        result.status = "cancelled";
                        result.summary = "用户拒绝操作";
                        return result;
                    }
                    if (revision != control.checkpoint()) {
                        step(events, stepId, step, maxSteps, action, "skipped", -1);
                        remember(history, "tool=" + action.tool + " 在确认期间发生暂停，旧动作作废，请根据新观察重新规划。");
                        events.emit("Agent：确认期间发生暂停，旧动作作废，重新规划");
                        continue;
                    }
                    frameErrors = 0;
                    String actionKey = observation.fingerprint + "|" + action.tool + "|" + action.element_id
                            + "|" + action.x + "|" + action.y + "|" + action.end_x + "|" + action.end_y
                            + "|" + action.package_name + "|" + action.text + "|" + action.target;
                    if (loopGuard.wouldRepeatCycle(actionKey)) {
                        throw new HandoffRequired("navigation_loop", "检测到同一组界面和动作反复往返，已在下一次操作前停止；任务未完成，请检查输入能力或目标识别");
                    }
                    AgentActionExecutor.Outcome outcome;
                    long started = System.nanoTime();
                    step(events, stepId, step, maxSteps, action, "running", -1);
                    try {
                        outcome = executor.execute(environment, action, observation, continuous);
                        control.checkpoint();
                        if (!outcome.dispatched) {
                            result.replans++;
                            remember(history, outcome.history(action));
                            if (continuous != null) continuous.save();
                            step(events, stepId, step, maxSteps, action, "replanning", -1);
                            int attempt = recovery.replanTarget();
                            events.emit("Agent 重新定位：" + outcome.code + " | " + outcome.feedback + " | " + attempt + "/3");
                            continue;
                        }
                        result.actionsExecuted++;
                        recovery.executed();
                        idle.actionExecuted();
                        if ("back".equals(action.tool) || "home".equals(action.tool)) {
                            events.emit("Agent 导航反馈：" + outcome.feedback);
                        }
                        step(events, stepId, step, maxSteps, action, "completed",
                                java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
                    } catch (Exception e) {
                        step(events, stepId, step, maxSteps, action,
                                e instanceof InterruptedException ? "cancelled" : e instanceof HandoffRequired ? "needs_user" : "failed",
                                java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
                        if (e instanceof InterruptedException) throw e;
                        if (e instanceof HandoffRequired) throw e;
                        // An execution error must not become a retriable parameter-validation error.
                        throw new AgentFailure(e instanceof AgentFailure ? e.getMessage()
                                : "动作执行失败：" + e.getClass().getSimpleName());
                    }
                    // Detect identical attempts on an unchanged page, not four legitimate taps on different pages.
                    loopGuard.record(actionKey, action.tool);
                    repeatedActions = !"wait".equals(action.tool) && actionKey.equals(lastActionKey) ? repeatedActions + 1 : 1;
                    lastActionKey = actionKey;
                    // Avoid retaining screenshots or provider reasoning in history/logs.
                    remember(history, outcome.history(action));
                    if (continuous != null) continuous.save();
                    if (repeatedActions >= 4) {
                        throw new HandoffRequired("repeated_action", "连续重复操作且未取得进展，请检查目标页面");
                    }
                    consecutiveErrors = 0;
                } catch (IllegalArgumentException e) {
                    remember(history, "动作被拒绝：" + e.getMessage());
                    String tool = action == null || action.tool == null ? "null"
                            : action.tool.matches("[a-z_]{1,32}") ? action.tool : "[非法工具名]";
                    events.emit("[WARN] Agent 参数被拒绝：tool=" + tool
                            + " | " + AgentTaskOutcome.reasonForLog(e.getMessage(), privateInputs)
                            + "；未执行，要求模型修正");
                    if (++consecutiveErrors >= 3) throw new AgentFailure("模型连续 3 次返回无效工具参数："
                            + AgentTaskOutcome.reasonForLog(e.getMessage(), privateInputs));
                }
                } catch (ObservationInvalidated invalidated) {
                    events.emit("Agent：截图期间方向/尺寸变化或暂停，旧规划作废，重新观察（未重放动作）");
                    if (!planned) { recovery.invalidObservation(); step--; AgentIdleWaiter.sleep(timing, control, 100); }
                } catch (AgentFrameAwaiter.Unavailable unavailable) {
                    if (continuous == null || unavailable.reason != AgentFrameAwaiter.Reason.FRAME_TIMEOUT) throw unavailable;
                    if (++frameErrors > 3 || ++frameRecoveries > 12) {
                        throw new HandoffRequired("capture_unavailable", "截图恢复次数已达上限，任务与检查点已保留；"
                                + "请检查全屏共享、锁屏或受保护画面后再运行。最后诊断：" + unavailable.getMessage());
                    }
                    step(events, runId + "_capture_" + frameRecoveries, step, maxSteps, null, "recovering", -1);
                    events.emit("[WARN] Agent 截图暂时不可用，暂停设备操作并有限恢复 | retry=" + frameErrors
                            + "/3 | total=" + frameRecoveries + "/12 | " + unavailable.getMessage());
                    environment.recoverCapture();
                    result.recoveries++;
                    AgentIdleWaiter.sleep(timing, control, 1000L << frameErrors);
                    // Discard the old response and observe afresh; never reuse a planned/approved click.
                    if (!planned) step--;
                }
            }
            result.error = "达到最大执行步数";
            result.reasonCode = "step_budget_exhausted";
        } catch (HandoffRequired e) {
            result.status = "needs_user";
            result.reasonCode = e.reasonCode;
            result.summary = e.getMessage();
            events.emit("[WARN] Agent 人工接管：reason_code=" + result.reasonCode + " | 原因="
                    + AgentTaskOutcome.reasonForLog(result.summary, privateInputs));
        } catch (AgentFrameAwaiter.Unavailable e) {
            result.error = e.getMessage();
            result.reasonCode = "capture_" + e.reason.name().toLowerCase(java.util.Locale.ROOT);
            if (continuous != null) {
                result.status = "needs_user";
                result.summary = e.getMessage();
                events.emit("[WARN] Agent 录屏需要处理：reason_code=" + result.reasonCode + " | " + e.getMessage());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            result.status = "cancelled";
            result.error = "运行已停止";
        } catch (Exception e) {
            // Never log an arbitrary transport exception: it may contain a key or URL query.
            result.error = e instanceof AgentFailure ? e.getMessage() : "Agent 执行失败：" + e.getClass().getSimpleName();
        } finally {
            result.elapsedMs = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - runStarted);
        }
        return result;
    }

    private static String changeToken(Observation observation) throws Exception {
        byte[] bytes = java.security.MessageDigest.getInstance("SHA-256")
                .digest(observation.changeFingerprint.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        StringBuilder result = new StringBuilder();
        for (byte b : bytes) result.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
        return result.toString();
    }

    private static void remember(List<String> history, String feedback) {
        history.add(feedback);
        if (history.size() > 12) history.remove(0);
    }

    public static class AgentFailure extends Exception {
        public AgentFailure(String message) { super(message); }
    }
    public static final class RetryableModelFailure extends AgentFailure {
        public RetryableModelFailure(String message) { super(message); }
    }
    public static final class ProtocolFailure extends AgentFailure {
        public ProtocolFailure(String message) { super(message); }
    }

    public static final class ObservationInvalidated extends Exception {}
    public static final class HandoffRequired extends AgentFailure {
        public final String reasonCode;
        public HandoffRequired(String reasonCode, String message) { super(message); this.reasonCode = reasonCode; }
    }
}
