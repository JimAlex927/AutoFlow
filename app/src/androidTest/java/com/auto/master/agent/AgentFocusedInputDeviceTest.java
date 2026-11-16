package com.auto.master.agent;

import android.os.Bundle;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.auto.master.auto.AutoAccessibilityService;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
@org.junit.FixMethodOrder(org.junit.runners.MethodSorters.NAME_ASCENDING)
public class AgentFocusedInputDeviceTest {
    private AutoAccessibilityService service() {
        // Default UiAutomation suppresses real accessibility services and makes this test meaningless.
        InstrumentationRegistry.getInstrumentation().getUiAutomation(
                android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
        long end = SystemClock.uptimeMillis() + 10000;
        while (AutoAccessibilityService.get() == null && SystemClock.uptimeMillis() < end) SystemClock.sleep(50);
        assertNotNull("Existing accessibility grant/service required", AutoAccessibilityService.get());
        return AutoAccessibilityService.get();
    }
    private AgentFocusedTextInput.State state(AutoAccessibilityService service) {
        AtomicReference<AgentFocusedTextInput.State> state = new AtomicReference<>();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> state.set(AgentFocusedTextInput.inspect(service)));
        return state.get();
    }

    @Test public void syntheticEditorAcceptsTextOnceWithoutEnterOrSendAndRejectsExistingDraft() throws Exception {
        AutoAccessibilityService service = service();
        try (ActivityScenario<AgentInputHarnessActivity> scenario = ActivityScenario.launch(AgentInputHarnessActivity.class)) {
            long end = SystemClock.uptimeMillis() + 7000;
            AgentFocusedTextInput.State current;
            do { current = state(service); if (current.ready && "com.auto.master".equals(current.packageName)) break; SystemClock.sleep(50); }
            while (SystemClock.uptimeMillis() < end);
            assertTrue("Focused editor connection must be available", current.ready);
            assertEquals("com.auto.master", current.packageName);
            SystemClock.sleep(250); // Allow the editor's initial selection callback to settle.
            current = state(service);
            AgentFocusedTextInput.Prepared prepared = AgentFocusedTextInput.prepare(current, current.packageName, "autoflow-test-only");
            AtomicReference<Exception> error = new AtomicReference<>();
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                try { AgentFocusedTextInput.commit(service, prepared); } catch (Exception e) { error.set(e); }
            });
            assertNull(error.get());
            SystemClock.sleep(300);
            scenario.onActivity(activity -> {
                assertEquals("autoflow-test-only", activity.editor.getText().toString());
                assertEquals("No Enter or Send action may be generated", 0, activity.submissions);
            });
            AgentFocusedTextInput.State nonEmpty = state(service);
            try { AgentFocusedTextInput.prepare(nonEmpty, nonEmpty.packageName, "must-not-append"); fail(); }
            catch (AgentEngine.HandoffRequired e) { assertEquals("editor_not_empty", e.reasonCode); }
            scenario.onActivity(activity -> assertEquals("autoflow-test-only", activity.editor.getText().toString()));
        }
    }

    /** Read-only diagnostic of actual service visibility; no control text or contact/chat data is printed. */
    @Test public void readOnlyTargetWindowStructureMetadata() {
        AutoAccessibilityService service = service();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            List<AccessibilityWindowInfo> windows = service.getWindows();
            if (windows == null) return;
            try {
                for (AccessibilityWindowInfo window : windows) {
                    AccessibilityNodeInfo root = window.getRoot();
                    if (root == null) continue;
                    try {
                        if (!"com.tencent.mm".contentEquals(root.getPackageName() == null ? "" : root.getPackageName())) continue;
                        int[] count = new int[3]; count(root, count, 0);
                        Bundle result = new Bundle();
                        result.putString("stream", "AGENT_READ_ONLY_DIAG package=com.tencent.mm nodes=" + count[0]
                                + " editable=" + count[1] + " set_text=" + count[2]
                                + " focused_input_supported=" + AgentFocusedTextInput.inspect(service).supported + "\n");
                        InstrumentationRegistry.getInstrumentation().sendStatus(0, result);
                    } finally { root.recycle(); }
                }
            } finally { for (AccessibilityWindowInfo window : windows) window.recycle(); }
        });
    }

    private void count(AccessibilityNodeInfo node, int[] counts, int depth) {
        if (depth > 48 || counts[0]++ > 2000) return;
        if (node.isEditable()) counts[1]++;
        for (AccessibilityNodeInfo.AccessibilityAction action : node.getActionList()) {
            if (action.getId() == AccessibilityNodeInfo.ACTION_SET_TEXT) counts[2]++;
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) { try { count(child, counts, depth + 1); } finally { child.recycle(); } }
        }
    }
}
