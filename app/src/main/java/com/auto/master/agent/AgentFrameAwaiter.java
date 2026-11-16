package com.auto.master.agent;

import java.util.function.Consumer;

/** Bounded, interruptible frame readiness wait. Owns rejected frames, never returns stale fallbacks. */
public final class AgentFrameAwaiter<T> {
    public interface Source<T> {
        boolean hasPermission();
        boolean isRunning();
        boolean start() throws Exception;
        T poll() throws Exception;
        boolean usable(T frame);
        void release(T frame);
        default String diagnostics() { return ""; }
    }

    public interface Timing {
        long nowMs();
        void sleep(long ms) throws InterruptedException;
    }

    public enum Reason { PERMISSION_REQUIRED, START_FAILED, SESSION_STOPPED, FRAME_TIMEOUT }

    public static final class Unavailable extends AgentEngine.AgentFailure {
        public final Reason reason;
        Unavailable(Reason reason, String message) { super(message); this.reason = reason; }
    }

    private final Source<T> source;
    private final AgentEngine.Control control;
    private final Timing timing;
    private final Consumer<String> events;

    public AgentFrameAwaiter(Source<T> source, AgentEngine.Control control, Timing timing, Consumer<String> events) {
        this.source = source;
        this.control = control;
        this.timing = timing;
        this.events = events;
    }

    public T await(long timeoutMs) throws Exception {
        if (timeoutMs <= 0 || timeoutMs > 10000) throw new IllegalArgumentException("截图等待时限必须为 1~10000ms");
        control.checkpoint();
        permission();
        boolean announced = false;
        if (!source.isRunning()) {
            events.accept("Agent 截图：已授权，正在启动采集并等待首帧");
            announced = true;
            boolean started;
            try { started = source.start(); }
            catch (InterruptedException e) { throw e; }
            catch (Exception e) {
                control.checkpoint();
                permission();
                throw new Unavailable(Reason.START_FAILED,
                        "录屏已授权，但采集初始化失败（" + e.getClass().getSimpleName()
                                + "），请检查录屏服务状态；不是未授权");
            }
            control.checkpoint();
            permission();
            if (!started) throw new Unavailable(Reason.START_FAILED,
                    "录屏已授权，但采集服务启动失败，请检查录屏服务状态；不是未授权");
        }
        long deadline = timing.nowMs() + timeoutMs;
        int missing = 0, rejected = 0;
        while (true) {
            long beforeCheckpoint = timing.nowMs();
            control.checkpoint();
            // Pause does not consume this local frame budget; the Agent's total deadline still applies.
            deadline += Math.max(0, timing.nowMs() - beforeCheckpoint);
            permission();
            if (!source.isRunning()) throw new Unavailable(Reason.SESSION_STOPPED,
                    "录屏采集会话已停止，当前没有可用画面，请检查录屏服务状态");
            T frame = source.poll();
            if (frame != null) {
                boolean transferred = false;
                try {
                    beforeCheckpoint = timing.nowMs();
                    control.checkpoint();
                    deadline += Math.max(0, timing.nowMs() - beforeCheckpoint);
                    permission();
                    if (!source.isRunning()) throw new Unavailable(Reason.SESSION_STOPPED, "录屏采集会话已停止");
                    if (source.usable(frame)) {
                        if (announced) events.accept("Agent 截图：画面已就绪");
                        transferred = true;
                        return frame;
                    }
                    rejected++;
                } finally { if (!transferred) source.release(frame); }
            } else missing++;
            if (!announced) {
                events.accept("Agent 截图：录屏已授权且采集运行，正在等待可用画面");
                announced = true;
            }
            long remaining = deadline - timing.nowMs();
            if (remaining <= 0) throw new Unavailable(Reason.FRAME_TIMEOUT,
                    "录屏已授权且采集运行，但等待 " + timeoutMs
                            + "ms 仍未取得可用画面（无帧或尺寸不匹配），请检查全屏共享、锁屏或受保护画面；不是未授权"
                            + " [null_polls=" + missing + ", rejected_frames=" + rejected + "] " + source.diagnostics());
            // Match the capture manager's 7 polls/sec limit instead of busy-polling or forcing a restart.
            timing.sleep(Math.min(150, remaining));
        }
    }

    private void permission() throws Unavailable {
        if (!source.hasPermission()) throw new Unavailable(Reason.PERMISSION_REQUIRED,
                "录屏授权缺失或已失效，请重新授予录屏权限");
    }
}
