package com.auto.master.agent;

/** Per-run recovery budgets, independent of persistence and task mode. */
final class AgentRunRecovery {
    private int targetFailures, modelFailures, invalidObservations;

    int replanTarget() throws AgentEngine.HandoffRequired {
        if (++targetFailures > 3) throw new AgentEngine.HandoffRequired("target_unavailable",
                "连续 4 次未能定位可执行目标，均未派发动作。请检查目标页面或输入能力。");
        return targetFailures;
    }
    int retryModel() throws AgentEngine.RetryableModelFailure {
        if (++modelFailures > 3) throw new AgentEngine.RetryableModelFailure("模型服务连续不可用，已完成 3 次有限重试；未执行设备动作");
        return modelFailures;
    }
    void invalidObservation() throws AgentEngine.HandoffRequired {
        if (++invalidObservations > 6) throw new AgentEngine.HandoffRequired("observation_unavailable",
                "连续无法取得同一窗口和方向的完整观察，请先停留在目标页面再运行");
    }
    void observed() { invalidObservations = 0; }
    void modelResponded() { modelFailures = 0; }
    void executed() { targetFailures = 0; }
}
