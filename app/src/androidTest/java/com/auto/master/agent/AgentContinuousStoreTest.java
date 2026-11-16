package com.auto.master.agent;

import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Disposable encrypted records only. No accessibility, model or messaging app calls. */
@RunWith(AndroidJUnit4.class)
public class AgentContinuousStoreTest {
    private final Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    private final String node = "continuous-store-test-" + java.util.UUID.randomUUID();
    private final AgentContinuousStore store = new AgentContinuousStore(context);
    @After public void cleanup() throws Exception {
        store.clear(node);
        android.content.SharedPreferences preferences = context.getSharedPreferences("agent_profiles_v1", Context.MODE_PRIVATE);
        android.content.SharedPreferences.Editor editor = preferences.edit();
        for (String key : preferences.getAll().keySet()) if (key.startsWith("continuous:" + node + ":")) editor.remove(key);
        assertTrue(editor.commit());
    }
    @Test public void encryptedStateSurvivesReopenButDoesNotCrossDefinitions() throws Exception {
        AgentContinuousState state = new AgentContinuousState(); state.memory = "synthetic secret marker";
        state.rounds = 4; state.history.add("synthetic feedback");
        store.save(node, "task-a", state);
        AgentContinuousState loaded = new AgentContinuousStore(context).load(node, "task-a");
        assertEquals(state.memory, loaded.memory); assertEquals(4, loaded.rounds);
        assertEquals("", store.load(node, "task-b").memory);
        for (Object value : context.getSharedPreferences("agent_continuous_v1", Context.MODE_PRIVATE).getAll().values()) {
            assertFalse(String.valueOf(value).contains("synthetic secret marker"));
        }
    }
    @Test public void changedDefinitionPreservesUncertainSideEffectUntilHumanAcknowledges() throws Exception {
        AgentContinuousState state = new AgentContinuousState(); state.memory = "keep this";
        state.pendingAction = true; state.pendingTool = "tap";
        store.save(node, "task-a", state);
        assertTrue(store.load(node, "task-b").pendingAction);
        store.acknowledge(node);
        AgentContinuousState loaded = store.load(node, "task-a");
        assertFalse(loaded.pendingAction); assertEquals("keep this", loaded.memory);
        assertTrue(loaded.history.get(0).contains("人工核实"));
    }
    @Test public void authorizationIsLocalAndRevokesChangedDefinitions() throws Exception {
        AgentProfileStore profiles = new AgentProfileStore(context);
        assertFalse(profiles.isContinuousAuthorized(node, "task-a"));
        profiles.authorizeContinuous(node, "task-a");
        assertTrue(profiles.isContinuousAuthorized(node, "task-a"));
        assertFalse(profiles.isContinuousAuthorized(node + "-imported", "task-a"));
        profiles.authorizeContinuous(node, "task-b");
        assertFalse(profiles.isContinuousAuthorized(node, "task-a"));
        assertTrue(profiles.isContinuousAuthorized(node, "task-b"));
    }
}
