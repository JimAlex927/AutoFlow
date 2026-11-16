package com.auto.master.agent;

/** Observe a dispatched action's effect; UI change is evidence, not semantic task completion. */
public final class AgentActionVerifier {
    public interface Probe { String fingerprint() throws Exception; }
    public enum Change { UNCHANGED, CHANGED_STABLE, CHANGED_UNSTABLE }

    public static final class Result {
        public final Change change;
        Result(Change change) { this.change = change; }
        public String feedback(String tool) {
            String observed = change == Change.UNCHANGED ? "未观察到窗口/控件树变化"
                    : change == Change.CHANGED_STABLE ? "观察到窗口/控件树变化并短暂稳定" : "界面有变化但仍在刷新";
            return "tool=" + tool + "，系统已接收请求；动作核验：" + observed
                    + "。这不证明目标好友/目标页面已打开或消息已送达；必须根据新观察核对目标。"
                    + (change == Change.UNCHANGED ? "不能仅凭返回 true 宣告成功，也不能盲目重发消息或重复提交。" : "");
        }
    }

    public static Result observe(String before, Probe probe, AgentEngine.Control control,
                                 AgentFrameAwaiter.Timing timing, long timeoutMs) throws Exception {
        if (timeoutMs <= 0 || timeoutMs > 5000) throw new IllegalArgumentException("动作核验时限必须为 1~5000ms");
        long deadline = timing.nowMs() + timeoutMs;
        String previous = before;
        int stableSamples = 0;
        Change change = Change.UNCHANGED;
        while (true) {
            long started = timing.nowMs();
            control.checkpoint();
            deadline += Math.max(0, timing.nowMs() - started);
            long remaining = deadline - timing.nowMs();
            if (remaining <= 0) return new Result(change);
            timing.sleep(Math.min(100, remaining));
            started = timing.nowMs();
            control.checkpoint();
            deadline += Math.max(0, timing.nowMs() - started);
            String current = probe.fingerprint();
            boolean changed = !before.equals(current);
            change = changed ? Change.CHANGED_UNSTABLE : Change.UNCHANGED;
            stableSamples = current.equals(previous) ? stableSamples + 1 : 0;
            previous = current;
            if (changed && stableSamples >= 3) return new Result(Change.CHANGED_STABLE);
        }
    }
}
