package com.auto.master.agent;

import org.junit.Test;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import static org.junit.Assert.*;

public class AgentFrameAwaiterTest {
    private static final class Frame {
        final boolean valid;
        int releases;
        Frame(boolean valid) { this.valid = valid; }
    }

    private static final class Fixture implements AgentFrameAwaiter.Source<Frame>, AgentFrameAwaiter.Timing {
        boolean permission = true, running = true, startSucceeds = true, revokeOnStart;
        long now, readyAt = Long.MAX_VALUE;
        int starts, polls, sleeps;
        final Frame ready = new Frame(true);
        final Queue<Frame> pending = new ArrayDeque<>();
        final List<String> logs = new ArrayList<>();
        Runnable afterSleep = () -> {}, duringPoll = () -> {};
        Exception startError;
        AgentEngine.Control control = () -> 0;

        public boolean hasPermission() { return permission; }
        public boolean isRunning() { return running; }
        public boolean start() throws Exception {
            starts++;
            if (startError != null) throw startError;
            if (revokeOnStart) permission = false;
            running = startSucceeds;
            return startSucceeds;
        }
        public Frame poll() {
            polls++;
            duringPoll.run();
            if (!pending.isEmpty()) return pending.remove();
            return now >= readyAt ? ready : null;
        }
        public boolean usable(Frame frame) { return frame.valid; }
        public void release(Frame frame) { frame.releases++; }
        public long nowMs() { return now; }
        public void sleep(long ms) { sleeps++; now += ms; afterSleep.run(); }
        Frame await(long timeout) throws Exception {
            return new AgentFrameAwaiter<>(this, control, this, logs::add).await(timeout);
        }
    }

    private AgentFrameAwaiter.Unavailable failure(Fixture f, AgentFrameAwaiter.Reason reason) throws Exception {
        try { f.await(3000); fail("Expected " + reason); }
        catch (AgentFrameAwaiter.Unavailable e) { assertEquals(reason, e.reason); return e; }
        throw new AssertionError();
    }

    @Test public void readyFrameHasNoAddedDelayAndOwnershipPassesToCaller() throws Exception {
        Fixture f = new Fixture(); f.readyAt = 0;
        assertSame(f.ready, f.await(3000));
        assertEquals(0, f.sleeps);
        assertEquals(0, f.starts);
        assertEquals(0, f.ready.releases);
        assertTrue(f.logs.isEmpty());
    }

    @Test public void authorizedColdStartWaitsForAsynchronousFirstFrame() throws Exception {
        Fixture f = new Fixture(); f.running = false; f.readyAt = 450;
        assertSame(f.ready, f.await(3000));
        assertEquals(1, f.starts);
        assertEquals(450, f.now);
        assertTrue(f.logs.get(0).contains("正在启动采集"));
        assertTrue(f.logs.get(f.logs.size() - 1).contains("画面已就绪"));
    }

    @Test public void transientNoFrameOnExistingSessionDoesNotRestartProjection() throws Exception {
        Fixture f = new Fixture(); f.readyAt = 300;
        assertSame(f.ready, f.await(3000));
        assertEquals(0, f.starts);
        assertEquals(300, f.now);
        assertTrue(f.logs.get(0).contains("采集运行"));
    }

    @Test public void frameTimeoutIsNotMisreportedAsMissingPermissionOrRetriedForever() throws Exception {
        Fixture f = new Fixture();
        AgentFrameAwaiter.Unavailable error = failure(f, AgentFrameAwaiter.Reason.FRAME_TIMEOUT);
        assertTrue(error.getMessage().contains("录屏已授权且采集运行"));
        assertEquals(3000, f.now);
        assertTrue(f.polls <= 21);
        assertEquals(0, f.starts);
        assertEquals(1, f.logs.size());
    }

    @Test public void genuinelyMissingPermissionFailsBeforeStartingOrPolling() throws Exception {
        Fixture f = new Fixture(); f.permission = false;
        failure(f, AgentFrameAwaiter.Reason.PERMISSION_REQUIRED);
        assertEquals(0, f.starts);
        assertEquals(0, f.polls);
    }

    @Test public void startupFailureIsDistinctFromPermissionFailure() throws Exception {
        Fixture f = new Fixture(); f.running = false; f.startSucceeds = false;
        failure(f, AgentFrameAwaiter.Reason.START_FAILED);
        assertEquals(1, f.starts);
        assertEquals(0, f.polls);
    }

    @Test public void revokedTokenDuringStartupRequestsAuthorizationNotBlindRestart() throws Exception {
        Fixture f = new Fixture(); f.running = false; f.startSucceeds = false; f.revokeOnStart = true;
        failure(f, AgentFrameAwaiter.Reason.PERMISSION_REQUIRED);
        assertEquals(1, f.starts);
    }

    @Test public void permissionRevokedDuringWaitFailsPromptly() throws Exception {
        Fixture f = new Fixture(); f.afterSleep = () -> f.permission = false;
        failure(f, AgentFrameAwaiter.Reason.PERMISSION_REQUIRED);
        assertEquals(150, f.now);
    }

    @Test public void stoppedCaptureSessionDoesNotReuseTheOldProjectionToken() throws Exception {
        Fixture f = new Fixture(); f.afterSleep = () -> f.running = false;
        failure(f, AgentFrameAwaiter.Reason.SESSION_STOPPED);
        assertEquals(0, f.starts);
        assertEquals(150, f.now);
    }

    @Test public void rejectsEmptyOrWrongOrientationFramesAndReleasesEachOne() throws Exception {
        Fixture f = new Fixture();
        Frame invalid = new Frame(false); f.pending.add(invalid); f.readyAt = 150;
        assertSame(f.ready, f.await(3000));
        assertEquals(1, invalid.releases);
        assertEquals(0, f.ready.releases);
    }

    @Test public void rejectedFrameIsNeverUsedAsTimeoutFallback() throws Exception {
        Fixture f = new Fixture(); Frame invalid = new Frame(false); f.pending.add(invalid);
        failure(f, AgentFrameAwaiter.Reason.FRAME_TIMEOUT);
        assertEquals(1, invalid.releases);
    }
    @Test public void timeoutReportsMissingVersusRejectedFramesSeparately() throws Exception {
        Fixture f = new Fixture(); f.pending.add(new Frame(false));
        AgentFrameAwaiter.Unavailable error = failure(f, AgentFrameAwaiter.Reason.FRAME_TIMEOUT);
        assertTrue(error.getMessage().contains("rejected_frames=1"));
        assertTrue(error.getMessage().contains("null_polls="));
    }

    @Test public void stopDuringWaitInterruptsWithoutWaitingForTheFrameTimeout() throws Exception {
        Fixture f = new Fixture();
        f.control = () -> { if (f.now >= 150) throw new InterruptedException(); return 0; };
        try { f.await(3000); fail(); } catch (InterruptedException expected) {}
        assertEquals(150, f.now);
        assertEquals(0, f.starts);
    }

    @Test public void stopAfterAcquiringFrameDisposesItInsteadOfReturningIt() throws Exception {
        Fixture f = new Fixture(); f.readyAt = 0;
        boolean[] stopped = {false};
        f.duringPoll = () -> stopped[0] = true;
        f.control = () -> { if (stopped[0]) throw new InterruptedException(); return 0; };
        try { f.await(3000); fail(); } catch (InterruptedException expected) {}
        assertEquals(1, f.ready.releases);
    }

    @Test public void pauseDoesNotConsumeTheLocalFrameWaitBudget() throws Exception {
        Fixture f = new Fixture(); f.readyAt = 5300;
        boolean[] pausedOnce = {false};
        f.control = () -> {
            if (!pausedOnce[0] && f.now >= 150) { pausedOnce[0] = true; f.now += 5000; }
            return pausedOnce[0] ? 1 : 0;
        };
        assertSame(f.ready, f.await(300));
        assertEquals(5300, f.now);
    }

    @Test public void agentTotalDeadlineStillAppliesWhileWaiting() throws Exception {
        Fixture f = new Fixture();
        f.control = () -> { if (f.now >= 300) throw new AgentEngine.AgentFailure("Agent 总时限已到"); return 0; };
        try { f.await(3000); fail(); }
        catch (AgentEngine.AgentFailure expected) { assertEquals("Agent 总时限已到", expected.getMessage()); }
        assertEquals(300, f.now);
    }

    @Test public void permissionRevokedAfterFrameAcquisitionReleasesThatFrame() throws Exception {
        Fixture f = new Fixture(); f.readyAt = 0;
        f.duringPoll = () -> f.permission = false;
        failure(f, AgentFrameAwaiter.Reason.PERMISSION_REQUIRED);
        assertEquals(1, f.ready.releases);
    }

    @Test public void startupExceptionHasControlledDiagnosticWithoutLeakingArbitraryDetails() throws Exception {
        Fixture f = new Fixture(); f.running = false;
        f.startError = new SecurityException("private runtime payload");
        AgentFrameAwaiter.Unavailable error = failure(f, AgentFrameAwaiter.Reason.START_FAILED);
        assertTrue(error.getMessage().contains("SecurityException"));
        assertFalse(error.getMessage().contains("private"));
        assertEquals(0, f.polls);
    }

    @Test public void interruptionDuringStartupIsNotWrappedAsAPermissionError() throws Exception {
        Fixture f = new Fixture(); f.running = false; f.startError = new InterruptedException();
        try { f.await(3000); fail(); } catch (InterruptedException expected) {}
        assertEquals(1, f.starts);
        assertEquals(0, f.polls);
    }
}
