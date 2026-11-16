package com.auto.master.agent;

import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

/** Disposable local authorization records only. No model, device actions or project writes. */
@RunWith(AndroidJUnit4.class)
public class AgentAuthorizationTest {
    private Context context;
    private AgentProfileStore store;
    private String node;
    private final List<String> keys = new ArrayList<>();

    @Before public void setup() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        store = new AgentProfileStore(context);
        node = "agent-mode-regression-" + java.util.UUID.randomUUID();
    }

    private void authorize(String prompt, boolean full) throws Exception {
        Method method = AgentProfileStore.class.getDeclaredMethod("consentToken",
                String.class, String.class, String.class, String.class, boolean.class);
        method.setAccessible(true);
        String token = (String) method.invoke(store, node, prompt, "", "test-profile", false);
        keys.add("consent:" + token);
        keys.add("full_access:" + node + ":" + token);
        store.authorize(node, prompt, "", "test-profile", false, full);
    }

    @Test public void fullAccessIsLocalAndBoundToTheExactDefinition() throws Exception {
        assertFalse(store.isFullAccessAuthorized(node, "task", "", "test-profile", false));
        authorize("task", true);
        assertTrue(store.isFullAccessAuthorized(node, "task", "", "test-profile", false));
        assertFalse(store.isFullAccessAuthorized(node + "-imported", "task", "", "test-profile", false));
        assertFalse(store.isFullAccessAuthorized(node, "edited task", "", "test-profile", false));
        assertFalse(store.isFullAccessAuthorized(node, "task", "other.package", "test-profile", false));
        assertFalse(store.isFullAccessAuthorized(node, "task", "", "other-profile", false));
        assertFalse(store.isFullAccessAuthorized(node, "task", "", "test-profile", true));
        for (String name : store.names()) assertFalse(name.startsWith("full_access:" + node));
    }

    @Test public void disablingFullAccessRevokesAutomaticExecutionButKeepsUploadConsent() throws Exception {
        authorize("task", true);
        authorize("task", false);
        assertFalse(store.isFullAccessAuthorized(node, "task", "", "test-profile", false));
        assertTrue(store.isAuthorized(node, "task", "", "test-profile", false));
    }

    @Test public void savingChangedDefinitionRevokesThePreviousFullAccessGrant() throws Exception {
        authorize("old task", true);
        authorize("new task", true);
        assertFalse(store.isFullAccessAuthorized(node, "old task", "", "test-profile", false));
        assertTrue(store.isFullAccessAuthorized(node, "new task", "", "test-profile", false));
    }

    @After public void cleanup() {
        if (context == null) return;
        android.content.SharedPreferences.Editor editor = context.getSharedPreferences("agent_profiles_v1", Context.MODE_PRIVATE).edit();
        for (String key : keys) editor.remove(key);
        assertTrue(editor.commit());
    }
}
