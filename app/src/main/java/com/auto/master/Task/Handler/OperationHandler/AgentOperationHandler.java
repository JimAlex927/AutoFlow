package com.auto.master.Task.Handler.OperationHandler;

import com.auto.master.Task.Operation.MetaOperation;
import com.auto.master.Task.Operation.OperationContext;
import com.auto.master.agent.*;
import com.auto.master.auto.AutoAccessibilityService;
import com.auto.master.auto.ScriptExecuteContext;
import com.auto.master.auto.ScriptRunner;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import java.util.*;
import java.util.concurrent.*;

/** All run-specific state is local: OperationHandler instances are cached across sessions. */
public final class AgentOperationHandler extends OperationHandler {
    public AgentOperationHandler() { setType(33); }

    @Override public boolean handle(MetaOperation operation, OperationContext context) {
        if (context == null) return false;
        AgentEngine.Result result = new AgentEngine.Result();
        result.status = "failed";
        Map<String, Object> input = operation.getInputMap();
        String resultVariable = VariableRuntimeUtils.getString(input, "AGENT_RESULT_VAR", "agent_result").trim();
        try {
            if (!DeviceInteractionGate.hasAgentLease()) {
                throw new AgentEngine.AgentFailure("Agent 必须直接作为流程节点运行，首版不支持被重试节点或脚本嵌套调用");
            }
            if (!Boolean.parseBoolean(VariableRuntimeUtils.getString(input, "AGENT_CONSENT", "false"))) {
                throw new AgentEngine.AgentFailure("尚未授权控件/截图上传，请在本机编辑 Agent 节点确认");
            }
            AutoAccessibilityService service = AutoAccessibilityService.get();
            ScriptExecuteContext session = ScriptRunner.getCurrentExecuteContext();
            if (service == null || session == null) throw new AgentEngine.AgentFailure("无障碍或脚本会话不可用");
            String task = VariableRuntimeUtils.applyTemplate(
                    VariableRuntimeUtils.getString(input, "AGENT_PROMPT", ""), context.variables);
            if (task.trim().isEmpty() || task.length() > 16000) throw new AgentEngine.AgentFailure("任务提示词必须为 1~16000 字");
            boolean continuous = Boolean.parseBoolean(VariableRuntimeUtils.getString(input, "AGENT_CONTINUOUS", "false"));
            int steps = number(input, "AGENT_MAX_STEPS", continuous ? 300 : 30, 1, continuous ? 10000 : 100);
            int seconds = number(input, "AGENT_TIMEOUT_SECONDS", continuous ? 3600 : 300, 15, continuous ? 86400 : 1800);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
            AgentEngine.Control control = () -> {
                if (System.nanoTime() >= deadline) throw new AgentEngine.AgentFailure("Agent 总时限已到（包括暂停和审批时间）");
                synchronized (session.pauseLock) {
                    while (session.paused && !session.stopped && Boolean.TRUE.equals(session.running)) {
                        session.pauseLock.wait(100);
                        if (System.nanoTime() >= deadline) throw new AgentEngine.AgentFailure("Agent 总时限已到");
                    }
                }
                if (session.stopped || !Boolean.TRUE.equals(session.running)
                        || Thread.currentThread().isInterrupted()) throw new InterruptedException();
                return session.pauseRevision.get();
            };
            AgentProfileStore store = new AgentProfileStore(service);
            String definition = AgentContinuousStore.definition(input);
            if (continuous && !store.isContinuousAuthorized(operation.getId(), definition)) {
                throw new AgentEngine.AgentFailure("持续任务未取得本机授权，请打开节点编辑、核对选项并保存");
            }
            String profileName = VariableRuntimeUtils.getString(input, "AGENT_PROFILE", "");
            boolean vision = Boolean.parseBoolean(VariableRuntimeUtils.getString(input, "AGENT_VISION", "false"));
            if (!store.isAuthorized(operation.getId(), VariableRuntimeUtils.getString(input, "AGENT_PROMPT", ""),
                    VariableRuntimeUtils.getString(input, "AGENT_PACKAGES", ""), profileName, vision)) {
                throw new AgentEngine.AgentFailure("此节点未取得本机上传授权（导入或修改后需打开编辑并保存确认）");
            }
            boolean fullAccess = Boolean.parseBoolean(VariableRuntimeUtils.getString(input, "AGENT_FULL_ACCESS", "false"));
            if (fullAccess && !store.isFullAccessAuthorized(operation.getId(),
                    VariableRuntimeUtils.getString(input, "AGENT_PROMPT", ""),
                    VariableRuntimeUtils.getString(input, "AGENT_PACKAGES", ""), profileName, vision)) {
                throw new AgentEngine.AgentFailure("Full Access 未取得本机授权，请打开编辑并明确勾选后保存");
            }
            if (context.runtimeLogSink != null) context.runtimeLogSink.log(fullAccess
                    ? "Agent 权限模式：Full Access（免逐步确认，所有工具均不受 App 允许列表限制，可暂停/停止）"
                    : "Agent 权限模式：逐步确认");
            AgentProfileStore.Profile profile = store.load(profileName);
            AgentContinuousOptions continuousOptions = continuous ? new AgentContinuousOptions() : null;
            AgentContinuousStore checkpoints = new AgentContinuousStore(service);
            // Expanded task and model identity isolate records when variables/profile values change.
            String checkpointDefinition = AgentContinuousStore.memoryDefinition(input) + "\n"
                    + task + "\n" + profile.baseUrl + "\n" + profile.model;
            if (continuousOptions != null) {
                boolean resume = Boolean.parseBoolean(VariableRuntimeUtils.getString(input, "AGENT_RESUME", "true"));
                continuousOptions.state = checkpoints.load(operation.getId(), checkpointDefinition);
                // Never discard a possibly executed action simply because resume was disabled.
                if (!resume && !continuousOptions.state.pendingAction) continuousOptions.state = new AgentContinuousState();
                continuousOptions.pollMs = number(input, "AGENT_POLL_SECONDS", 5, 1, 60) * 1000;
                continuousOptions.idleModelIntervalMs = 15000;
                continuousOptions.checkpoint = state -> checkpoints.save(operation.getId(), checkpointDefinition, state);
                if (context.runtimeLogSink != null) context.runtimeLogSink.log("Agent 持续任务：最多 " + seconds
                        + " 秒 / " + steps + " 次模型规划；本地观察间隔=" + continuousOptions.pollMs
                        + "ms；已保存轮数=" + continuousOptions.state.rounds);
            }
            ScriptRunner.ScriptExecutionListener listener = ScriptRunner.getCurrentListener();
            String sessionId = ScriptRunner.getCurrentSessionId();
            android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
            try (AgentModelClient model = new AgentModelClient(profile, control, fullAccess, continuous,
                         Boolean.parseBoolean(VariableRuntimeUtils.getString(input, "AGENT_GENERATED_REPLIES", "false")));
                 AndroidAgentEnvironment environment = new AndroidAgentEnvironment(service,
                         VariableRuntimeUtils.getString(input, "AGENT_PACKAGES", ""), vision, session, control, fullAccess,
                         message -> { if (context.runtimeLogSink != null) context.runtimeLogSink.log(message); })) {
                ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread thread = new Thread(r, "AgentCancellation");
                    thread.setDaemon(true);
                    return thread;
                });
                watchdog.scheduleWithFixedDelay(() -> {
                    if (session.stopped || !Boolean.TRUE.equals(session.running) || System.nanoTime() >= deadline) {
                        model.close();
                        environment.close();
                    }
                }, 100, 100, TimeUnit.MILLISECONDS);
                try {
                    result = new AgentEngine().run(task, steps, control, model, environment, new AgentEngine.Events() {
                        @Override public void emit(String message) {
                            if (context.runtimeLogSink != null) context.runtimeLogSink.log(message);
                        }
                        @Override public void onStep(AgentEngine.StepEvent event) {
                            if (listener == null) return;
                            CountDownLatch ready = "running".equals(event.state) && "wait".equals(event.tool)
                                    ? new CountDownLatch(1) : null;
                            main.post(() -> listener.onAgentStep(sessionId, operation.getId(), event, ready));
                            // Like a normal delay node, wait until the overlay has started, with a bounded fallback.
                            if (ready != null) {
                                try { ready.await(1000, TimeUnit.MILLISECONDS); }
                                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                            }
                        }
                    }, continuousOptions);
                    if (session.stopped || !Boolean.TRUE.equals(session.running)) {
                        result.status = "cancelled";
                        result.error = "运行已停止，迟到的模型结果已丢弃";
                    } else if (System.nanoTime() >= deadline) {
                        result.status = "failed";
                        result.error = "Agent 总时限已到";
                        result.reasonCode = "time_budget_exhausted";
                    }
                    if (continuous && result.completed()) checkpoints.clear(operation.getId());
                } finally {
                    watchdog.shutdownNow();
                    if (listener != null) main.post(() -> listener.onAgentFinished(sessionId, operation.getId()));
                }
            }
        } catch (Exception e) {
            result.status = e instanceof InterruptedException ? "cancelled" : "failed";
            result.error = e instanceof AgentEngine.AgentFailure ? e.getMessage()
                    : "Agent 配置或执行初始化失败，请检查本机模型配置和允许的 App";
        }
        Gson gson = new Gson();
        Map<String, Object> output = gson.fromJson(gson.toJson(result), new TypeToken<Map<String, Object>>() {}.getType());
        if (context.variables == null) context.variables = new HashMap<>();
        if (!resultVariable.isEmpty()) context.variables.put(resultVariable, output);
        Map<String, Object> response = new HashMap<>();
        response.put(MetaOperation.MATCHED, result.completed());
        response.put(MetaOperation.RESULT, output);
        response.put("agent_status", result.status);
        response.put("agent_steps", result.steps);
        response.put("agent_reason_code", result.reasonCode);
        context.currentResponse = response;
        context.lastOperation = operation;
        if (context.runtimeLogSink != null) context.runtimeLogSink.log("Agent 结束：" + result.status
                + " | 模型轮次=" + result.steps + " | 动作正常返回=" + result.actionsExecuted
                + " | 重新定位=" + result.replans + " | 恢复=" + result.recoveries
                + " | 等待轮次=" + result.idleRounds + " | 总耗时=" + result.elapsedMs / 1000 + "s"
                + (result.reasonCode == null ? "" : " | reason_code=" + result.reasonCode)
                + (result.error == null ? "" : " | " + result.error));
        return true; // Success/failure routing is handled by MATCHED, not an execution-thread crash.
    }

    private static int number(Map<String, Object> input, String key, int fallback, int min, int max) {
        try {
            int value = (int) Double.parseDouble(VariableRuntimeUtils.getString(input, key, String.valueOf(fallback)));
            return Math.max(min, Math.min(value, max));
        } catch (NumberFormatException e) { return fallback; }
    }
}
