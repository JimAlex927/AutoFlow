package com.auto.master.floatwin;

import android.content.Context;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.view.WindowManager;
import android.graphics.Rect;
import android.view.MotionEvent;
import android.view.InputDevice;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.TextView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.auto.master.agent.AgentProfileStore;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.File;
import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/** Does not call a model or touch operations.json. Uses disposable local encrypted profiles only. */
@RunWith(AndroidJUnit4.class)
public class AgentNodeDialogTest {
    private Context context;
    private AgentNodeDialog dialog;
    private View root;
    private String profileName;
    private final AtomicInteger saves = new AtomicInteger();
    private boolean saveSucceeds;
    private volatile org.json.JSONObject savedInput;

    private void main(Runnable action) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(action);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
    }
    @Before public void open() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assumeTrue("Test requires the app's existing overlay grant", Settings.canDrawOverlays(context));
        profileName = "agent-ui-regression-" + java.util.UUID.randomUUID();
        main(() -> {
            FloatWindowHost host = new TestHost(context);
            dialog = new AgentNodeDialog(host, new DialogHelpers(host));
            dialog.show(null, (input, name) -> { savedInput = input; saves.incrementAndGet(); return saveSucceeds; }, null);
            try {
                Field field = AgentNodeDialog.class.getDeclaredField("view");
                field.setAccessible(true);
                root = (View) field.get(dialog);
            } catch (Exception e) { throw new AssertionError(e); }
            edit("agent_profile").setText(profileName);
            // Do not carry any existing user's profile values into disposable test profiles.
            edit("agent_url").setText("");
            edit("agent_model").setText("");
            edit("agent_api_key").setText("");
            if (root.findViewWithTag("agent_model_section").getVisibility() != View.VISIBLE) {
                root.findViewWithTag("agent_model_toggle").performClick();
            }
        });
    }
    @After public void cleanup() {
        if (dialog != null) main(dialog::close);
        if (context != null && profileName != null) {
            context.getSharedPreferences("agent_profiles_v1", Context.MODE_PRIVATE).edit().remove(profileName).commit();
        }
    }
    private EditText edit(String tag) { return root.findViewWithTag(tag); }
    private String status() { return ((TextView) root.findViewWithTag("agent_status")).getText().toString(); }
    private void configure() {
        edit("agent_url").setText("https://example.invalid/v1");
        edit("agent_model").setText("test-model-no-network");
        edit("agent_prompt").setText("configuration test only");
        edit("agent_packages").setText("com.android.settings");
        ((CheckBox) root.findViewWithTag("agent_consent")).setChecked(true);
    }
    private void awaitSave() {
        long end = SystemClock.uptimeMillis() + 10000;
        while (saves.get() == 0 && SystemClock.uptimeMillis() < end) SystemClock.sleep(50);
        main(() -> {});
        assertEquals("Save callback was not reached", 1, saves.get());
    }
    @Test public void continuousModePersistsBudgetsAndRequiresSeparateReplyAuthorization() {
        main(() -> {
            configure();
            ((CheckBox) root.findViewWithTag("agent_continuous")).setChecked(true);
            assertEquals("300", edit("agent_max_steps").getText().toString());
            assertEquals("3600", edit("agent_timeout_seconds").getText().toString());
            assertFalse(((CheckBox) root.findViewWithTag("agent_generated_replies")).isChecked());
            ((CheckBox) root.findViewWithTag("agent_generated_replies")).setChecked(true);
            root.findViewWithTag("agent_confirm").performClick();
            assertTrue(status().contains("Full Access"));
            assertEquals(0, saves.get());
            ((CheckBox) root.findViewWithTag("agent_full_access")).setChecked(true);
            root.findViewWithTag("agent_confirm").performClick();
        });
        awaitSave();
        assertTrue(savedInput.optBoolean("AGENT_CONTINUOUS"));
        assertTrue(savedInput.optBoolean("AGENT_GENERATED_REPLIES"));
        assertEquals(3600, savedInput.optInt("AGENT_TIMEOUT_SECONDS"));
        assertEquals(300, savedInput.optInt("AGENT_MAX_STEPS"));
    }
    @Test public void recoveryControlsRemainVisibleAtTopWhenContinuousModeIsOff() {
        main(() -> {
            dialog.close();
            try {
                org.json.JSONObject existing = new org.json.JSONObject();
                existing.put("id", "ui-recovery-fixture"); existing.put("name", "recovery fixture");
                existing.put("inputMap", new org.json.JSONObject().put("AGENT_CONTINUOUS", false));
                FloatWindowHost host = new TestHost(context);
                dialog = new AgentNodeDialog(host, new DialogHelpers(host));
                dialog.show(existing, (input, name) -> false, null);
                Field field = AgentNodeDialog.class.getDeclaredField("view"); field.setAccessible(true);
                root = (View) field.get(dialog);
            } catch (Exception e) { throw new AssertionError(e); }
        });
        main(() -> {
            assertTrue(root.findViewWithTag("agent_recovery_section").isShown());
            assertTrue(root.findViewWithTag("agent_acknowledge_checkpoint").isShown());
            Rect bounds = new Rect();
            assertTrue(root.findViewWithTag("agent_acknowledge_checkpoint").getGlobalVisibleRect(bounds));
            assertFalse(((CheckBox) root.findViewWithTag("agent_continuous")).isChecked());
        });
    }
    @Test public void emptyConnectionShowsPersistentErrorAndDoesNotDisableTest() {
        main(() -> {
            root.findViewWithTag("agent_test").performClick();
            assertTrue(status().contains("HTTPS"));
            assertTrue(root.findViewWithTag("agent_test").isEnabled());
            assertNotNull(edit("agent_url").getError());
        });
        assertEquals(0, saves.get());
    }
    @Test public void collapsedConnectionSettingsExpandOnValidationWithoutLosingTask() {
        main(() -> {
            edit("agent_prompt").setText("keep this task");
            View section = root.findViewWithTag("agent_model_section");
            if (section.getVisibility() == View.VISIBLE) root.findViewWithTag("agent_model_toggle").performClick();
            assertEquals(View.GONE, section.getVisibility());
            edit("agent_url").setText("");
            root.findViewWithTag("agent_confirm").performClick();
            assertEquals(View.VISIBLE, section.getVisibility());
            assertEquals("keep this task", edit("agent_prompt").getText().toString());
            assertNotNull(edit("agent_url").getError());
        });
        assertEquals(0, saves.get());
    }
    @Test public void realTouchReachesConnectionButtonInsideScrollView() {
        Rect bounds = new Rect();
        main(() -> {
            View button = root.findViewWithTag("agent_test");
            button.requestRectangleOnScreen(new Rect(0, 0, button.getWidth(), button.getHeight()), true);
        });
        SystemClock.sleep(150); // Allow the scroll position to reach the input/render frame.
        main(() -> {
            View button = root.findViewWithTag("agent_test");
            assertTrue(button.getGlobalVisibleRect(bounds));
            int[] screen = new int[2];
            button.getLocationOnScreen(screen);
            // getGlobalVisibleRect is root-local, not screen-local for an overlay window.
            bounds.set(screen[0], screen[1], screen[0] + button.getWidth(), screen[1] + button.getHeight());
        });
        long time = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(time, time, MotionEvent.ACTION_DOWN, bounds.centerX(), bounds.centerY(), 0);
        MotionEvent up = MotionEvent.obtain(time, time + 60, MotionEvent.ACTION_UP, bounds.centerX(), bounds.centerY(), 0);
        down.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        up.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        try {
            InstrumentationRegistry.getInstrumentation().sendPointerSync(down);
            InstrumentationRegistry.getInstrumentation().sendPointerSync(up);
        } finally { down.recycle(); up.recycle(); }
        long deadline = SystemClock.uptimeMillis() + 2000;
        java.util.concurrent.atomic.AtomicBoolean changed = new java.util.concurrent.atomic.AtomicBoolean();
        while (!changed.get() && SystemClock.uptimeMillis() < deadline) {
            main(() -> changed.set(status().contains("HTTPS")));
            if (!changed.get()) SystemClock.sleep(50);
        }
        assertTrue("Actual touch should run validation, not be intercepted by the scroll/drag layer", changed.get());
    }
    @Test public void invalidSaveIsVisibleAndFocusesMissingTask() {
        main(() -> {
            configure(); edit("agent_prompt").setText("");
            root.findViewWithTag("agent_confirm").performClick();
            assertTrue(status().contains("任务提示词"));
            assertNotNull(edit("agent_prompt").getError());
        });
        assertEquals(0, saves.get());
    }
    @Test public void validConfigurationSavesWithoutConnectionTestAndRoundTripsKeystore() throws Exception {
        saveSucceeds = true;
        main(() -> { configure(); root.findViewWithTag("agent_confirm").performClick(); });
        awaitSave();
        assertEquals("test-model-no-network", new AgentProfileStore(context).load(profileName).model);
        assertFalse(savedInput.optBoolean("AGENT_FULL_ACCESS"));
    }

    @Test public void fullAccessCanSaveWithoutAnAppAllowlist() {
        saveSucceeds = true;
        main(() -> {
            configure();
            edit("agent_packages").setText("");
            ((CheckBox) root.findViewWithTag("agent_full_access")).setChecked(true);
            root.findViewWithTag("agent_confirm").performClick();
        });
        awaitSave();
        assertTrue(savedInput.optBoolean("AGENT_FULL_ACCESS"));
        assertEquals("", savedInput.optString("AGENT_PACKAGES"));
    }
    @Test public void persistenceFailureIsVisibleAndSaveCanBeRetried() {
        saveSucceeds = false;
        main(() -> { configure(); root.findViewWithTag("agent_confirm").performClick(); });
        awaitSave();
        main(() -> {
            assertTrue(status().contains("写入当前 Task 失败"));
            assertTrue(root.findViewWithTag("agent_confirm").isEnabled());
        });
    }
    @Test public void keyVisibilitySwitchPreservesValueAndSelection() {
        main(() -> {
            EditText key = edit("agent_api_key");
            key.setText("regression-key-not-real");
            key.setSelection(4);
            assertTrue(key.getTransformationMethod() instanceof android.text.method.PasswordTransformationMethod);
            CheckBox toggle = root.findViewWithTag("agent_show_key");
            toggle.setChecked(true);
            assertNull(key.getTransformationMethod());
            assertTrue(key.getText().toString().equals("regression-key-not-real"));
            assertEquals(4, key.getSelectionStart());
            toggle.setChecked(false);
            assertTrue(key.getTransformationMethod() instanceof android.text.method.PasswordTransformationMethod);
            assertTrue(key.getText().toString().equals("regression-key-not-real"));
        });
    }
    @Test public void explicitPasteReadsTextAndRestoresOriginalClipboard() {
        main(() -> {
            EditText key = edit("agent_api_key");
            key.requestFocus();
            android.content.ClipboardManager clipboard = (android.content.ClipboardManager)
                    context.getSystemService(Context.CLIPBOARD_SERVICE);
            android.content.ClipData previous = clipboard.getPrimaryClip();
            try {
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("regression", "  regression-key-not-real  "));
                root.findViewWithTag("agent_paste_key").performClick();
                assertTrue("Explicit paste should fill the field", key.getText().toString().equals("regression-key-not-real"));
                assertTrue(status().contains("已粘贴"));
            } finally {
                if (previous != null) clipboard.setPrimaryClip(previous);
                else if (android.os.Build.VERSION.SDK_INT >= 28) clipboard.clearPrimaryClip();
                else clipboard.setPrimaryClip(android.content.ClipData.newPlainText("", ""));
            }
        });
    }
    @Test public void httpProfileSavesAndShowsWarning() throws Exception {
        saveSucceeds = true;
        main(() -> {
            configure();
            edit("agent_url").setText("http://127.0.0.1:12000/v1");
            assertEquals(View.VISIBLE, root.findViewWithTag("agent_http_warning").getVisibility());
            root.findViewWithTag("agent_confirm").performClick();
        });
        awaitSave();
        assertTrue(new AgentProfileStore(context).load(profileName).baseUrl.startsWith("http://"));
    }
    private static class TestHost implements FloatWindowHost {
        private final Context context;
        TestHost(Context app) { context = new ContextThemeWrapper(app, android.R.style.Theme_Material_Light); }
        public Context getContext() { return context; }
        public WindowManager getWindowManager() { return (WindowManager) context.getSystemService(Context.WINDOW_SERVICE); }
        public int dp(int value) { return Math.round(value * context.getResources().getDisplayMetrics().density); }
        public File getProjectsRootDir() { return context.getCacheDir(); }
        public File getCurrentProjectDir() { return null; }
        public File getCurrentTaskDir() { return null; }
        public void showToast(String text) { /* Test asserts the persistent in-dialog feedback. */ }
        public void showTemplateMaskEditorByName(String name, Runnable onSaved) {}
        public void showTemplateBboxPreview(String name) {}
        public void showRawBboxPreview(int x, int y, int width, int height) {}
    }
}
