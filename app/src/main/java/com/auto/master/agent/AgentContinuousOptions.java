package com.auto.master.agent;

/** Optional continuous execution; the legacy engine entry point stays one-shot. */
public final class AgentContinuousOptions {
    public interface Checkpoint { void save(AgentContinuousState state) throws Exception; }
    public interface Timing { void sleep(long milliseconds) throws InterruptedException; }
    public AgentContinuousState state = new AgentContinuousState();
    public Checkpoint checkpoint = state -> {};
    public Timing timing = Thread::sleep;
    public java.util.function.LongSupplier nowMs = () -> java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime());
    public int idleModelIntervalMs;
    public int pollMs = 5000;

    void save() throws AgentEngine.AgentFailure {
        state.normalize();
        try { checkpoint.save(state); }
        catch (Exception e) { throw new AgentEngine.AgentFailure("持续任务检查点保存失败，已停止以避免重复操作"); }
    }
}
