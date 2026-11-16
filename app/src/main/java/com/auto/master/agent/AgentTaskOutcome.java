package com.auto.master.agent;

import java.util.ArrayList;
import java.util.List;

/** Separate handler completion from task completion, with bounded user-facing diagnostics. */
public final class AgentTaskOutcome {
    private AgentTaskOutcome() {}

    public static String label(String status) {
        if ("completed".equals(status)) return "模型报告任务完成";
        if ("needs_user".equals(status)) return "需要人工接管，任务未完成";
        if ("cancelled".equals(status)) return "已取消，任务未完成";
        return "执行失败，任务未完成";
    }

    public static String doneLine(String id, String status, boolean handlerOk, long costMs) {
        boolean completed = handlerOk && "completed".equals(status);
        return "[done] " + id + " | agent_status=" + status + " | task_completed=" + completed
                + " | handler_ok=" + handlerOk + " | " + label(handlerOk ? status : "failed")
                + (costMs < 0 ? "" : " | " + costMs + "ms");
    }

    public static String reasonForLog(String summary, List<String> privateInputs) {
        if (summary == null || summary.trim().isEmpty()) return "模型未提供具体原因，请查看 reason_code 并补充任务信息";
        String safe = summary;
        List<String> inputs = new ArrayList<>(privateInputs);
        inputs.sort((a, b) -> Integer.compare(b.length(), a.length()));
        for (String text : inputs) if (!text.isEmpty()) safe = safe.replace(text, "[输入正文已隐藏]");
        safe = safe.replaceAll("(?i)Bearer\\s+[^\\s,;，；]+", "Bearer [已隐藏]")
                .replaceAll("sk-[A-Za-z0-9_-]{6,}", "[Key 已隐藏]")
                .replaceAll("[\\p{Cntrl}]", " ");
        return safe.substring(0, Math.min(400, safe.length()));
    }
}
