package com.auto.master.agent;

import android.animation.TimeAnimator;
import android.content.Context;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.auto.master.R;
import com.auto.master.auto.AutoAccessibilityService;
import com.auto.master.auto.ScriptExecuteContext;
import com.auto.master.floatwin.FloatWindowHost;
import com.auto.master.floatwin.StepAndDelayOverlayManager;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.*;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/** Real Android wait + native overlay, deterministic model. No API calls or project/profile writes. */
@RunWith(AndroidJUnit4.class)
public class AgentTemporaryStepTest {
    private StepAndDelayOverlayManager overlays;
    private final ScriptExecuteContext session = new ScriptExecuteContext();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final CountDownLatch waiting = new CountDownLatch(1);
    private final List<String> logs = new CopyOnWriteArrayList<>();
    private final List<AgentEngine.StepEvent> events = new CopyOnWriteArrayList<>();
    private AndroidAgentEnvironment environment;

    private void main(Runnable action) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(action);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
    }

    @Before public void setup() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assumeTrue("Existing overlay permission required", Settings.canDrawOverlays(context));
        assumeTrue("Existing accessibility service required", AutoAccessibilityService.get() != null);
        session.running = true;
        main(() -> overlays = new StepAndDelayOverlayManager(new TestHost(context)));
        environment = new AndroidAgentEnvironment(AutoAccessibilityService.get(), "com.android.settings", false,
                session, this::checkpoint);
    }

    private long checkpoint() throws InterruptedException {
        synchronized (session.pauseLock) {
            while (session.paused && !session.stopped) session.pauseLock.wait(100);
        }
        if (session.stopped || Thread.currentThread().isInterrupted()) throw new InterruptedException();
        return session.pauseRevision.get();
    }

    private Future<AgentEngine.Result> start(int duration) {
        return worker.submit(() -> {
            try {
                return new AgentEngine().run("deterministic wait test", 3, this::checkpoint, (task, o, history) -> {
                    AgentEngine.Action a = new AgentEngine.Action();
                    a.observation_id = o.id;
                    a.tool = history.isEmpty() ? "wait" : "finish";
                    if (history.isEmpty()) a.duration_ms = duration;
                    return a;
                }, new AgentEngine.Environment() {
                    int observation;
                    public AgentEngine.Observation observe() {
                        return new AgentEngine.Observation("o" + ++observation, "test", "test", null);
                    }
                    public boolean isFresh(AgentEngine.Observation o) { return true; }
                    public boolean approve(AgentEngine.Action a) { return true; }
                    public String execute(AgentEngine.Action a, AgentEngine.Observation o) throws Exception {
                        return environment.execute(a, o);
                    }
                }, new AgentEngine.Events() {
                    public void emit(String message) { logs.add(message); }
                    public void onStep(AgentEngine.StepEvent event) {
                        events.add(event);
                        main(() -> {
                            overlays.showAgentStep(event);
                            if ("running".equals(event.state) && "wait".equals(event.tool)) {
                                overlays.startTemporaryDelay(event.id, event.durationMs, waiting::countDown);
                            } else if (event.terminal()) overlays.stopDelayIfMatch(event.id);
                        });
                    }
                });
            } finally { main(() -> overlays.stopDelay()); }
        });
    }

    @Test public void tenSecondWaitShowsNativeProgressAndFreezesWhilePaused() throws Exception {
        long started = SystemClock.uptimeMillis();
        Future<AgentEngine.Result> result = start(10000);
        assertTrue(waiting.await(5, TimeUnit.SECONDS));
        SystemClock.sleep(200);
        main(() -> {
            View indicator = field(overlays, "stepOverlayView");
            assertTrue(((TextView) indicator.findViewById(R.id.tv_step_op_name)).getText().toString().contains("临时延时"));
            assertTrue(((TextView) indicator.findViewById(R.id.tv_step_info)).getText().toString().contains("10000ms"));
            View delay = field(overlays, "delayOverlayView");
            assertEquals(View.VISIBLE, delay.getVisibility());
            TimeAnimator animator = field(delay, "frameAnimator");
            assertTrue(animator.isStarted());
            session.pause();
            overlays.setPaused(true);
            assertTrue(animator.isPaused());
        });
        long pausedAt = elapsed();
        SystemClock.sleep(400);
        assertEquals("Animation advanced during pause", pausedAt, elapsed());
        assertFalse(result.isDone());
        main(() -> { session.resume(); overlays.setPaused(false); });
        SystemClock.sleep(200);
        assertTrue(elapsed() > pausedAt);
        assertTrue(result.get(15, TimeUnit.SECONDS).completed());
        // Wait checkpoints are bounded 50ms slices; allow that boundary tolerance around pause.
        assertTrue(SystemClock.uptimeMillis() - started >= 10300);
        assertTrue(logs.toString().contains("计划延时=10000ms"));
        assertTrue(logs.toString().contains("实际耗时="));
        AgentEngine.StepEvent completed = events.stream()
                .filter(e -> "wait".equals(e.tool) && "completed".equals(e.state)).findFirst().get();
        assertTrue(completed.elapsedMs >= 10300);
        main(() -> assertEquals(View.GONE, ((View) field(overlays, "delayOverlayView")).getVisibility()));
    }

    @Test public void stopCancelsLongWaitAndRemovesItsAnimation() throws Exception {
        Future<AgentEngine.Result> result = start(300000);
        assertTrue(waiting.await(5, TimeUnit.SECONDS));
        main(() -> { session.stop(); overlays.stopDelay(); });
        assertEquals("cancelled", result.get(3, TimeUnit.SECONDS).status);
        assertTrue(events.stream().anyMatch(e -> "wait".equals(e.tool) && "cancelled".equals(e.state)));
        assertFalse(events.stream().anyMatch(e -> "wait".equals(e.tool) && "completed".equals(e.state)));
        main(() -> {
            View delay = field(overlays, "delayOverlayView");
            TimeAnimator animator = field(delay, "frameAnimator");
            assertEquals(View.GONE, delay.getVisibility());
            assertFalse(animator.isStarted());
        });
    }

    private long elapsed() {
        long[] value = {0};
        main(() -> {
            Object delay = field(overlays, "delayOverlayView");
            try {
                Method method = delay.getClass().getDeclaredMethod("currentElapsedMs");
                method.setAccessible(true);
                value[0] = (Long) method.invoke(delay);
            } catch (Exception e) { throw new AssertionError(e); }
        });
        return value[0];
    }

    @SuppressWarnings("unchecked") private static <T> T field(Object object, String name) {
        try {
            Field field = object.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return (T) field.get(object);
        } catch (Exception e) { throw new AssertionError(e); }
    }

    @After public void cleanup() throws Exception {
        session.stop();
        if (environment != null) environment.close();
        worker.shutdownNow();
        worker.awaitTermination(5, TimeUnit.SECONDS);
        if (overlays != null) main(overlays::destroy);
    }

    private static final class TestHost implements FloatWindowHost {
        private final Context context;
        TestHost(Context app) { context = new ContextThemeWrapper(app, android.R.style.Theme_Material_Light); }
        public Context getContext() { return context; }
        public WindowManager getWindowManager() { return (WindowManager) context.getSystemService(Context.WINDOW_SERVICE); }
        public int dp(int value) { return Math.round(value * context.getResources().getDisplayMetrics().density); }
        public File getProjectsRootDir() { return context.getCacheDir(); }
        public File getCurrentProjectDir() { return null; }
        public File getCurrentTaskDir() { return null; }
        public void showToast(String text) {}
        public void showTemplateMaskEditorByName(String name, Runnable saved) {}
        public void showTemplateBboxPreview(String name) {}
        public void showRawBboxPreview(int x, int y, int w, int h) {}
    }
}
