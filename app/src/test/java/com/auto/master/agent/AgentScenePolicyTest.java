package com.auto.master.agent;

import com.google.gson.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class AgentScenePolicyTest {
    private JsonObject item(String text) {
        JsonObject item = new JsonObject(); item.addProperty("text", text); item.addProperty("description", "");
        item.addProperty("resource_id", "app:id/search"); item.addProperty("class", "TextView"); return item;
    }
    private AgentNodeActionTargets.Node node(int window, int left, boolean enabled) {
        return new AgentNodeActionTargets.Node("/1", "app", window, left, 20, left + 100, 60, true, enabled, false, true, false);
    }
    @Test public void stableTargetIgnoresObservationIdsAndFocusChurn() {
        JsonObject before = item("搜索"), after = item("搜索");
        before.addProperty("id", "e1"); after.addProperty("id", "e9");
        before.addProperty("focused", false); after.addProperty("focused", true);
        assertTrue(AgentScenePolicy.sameControl(before, after, node(1, 10, true), node(1, 10, true)));
    }
    @Test public void directNodeExecutionAllowsMovementOfTheSameControl() {
        assertTrue(AgentScenePolicy.sameIdentity(item("搜索"), item("搜索"), node(1, 10, true), node(1, 50, true)));
    }
    @Test public void directExecutionStillRejectsReplacedDisabledOrDifferentWindowTarget() {
        JsonObject item = item("发送");
        assertFalse(AgentScenePolicy.sameIdentity(item, item("删除"), node(1, 10, true), node(1, 10, true)));
        assertFalse(AgentScenePolicy.sameIdentity(item, item, node(1, 10, true), node(1, 10, false)));
        assertFalse(AgentScenePolicy.sameIdentity(item, item, node(1, 10, true), node(2, 10, true)));
    }
    @Test public void movingChangingDisabledOrReplacedTargetIsRejected() {
        JsonObject item = item("搜索");
        assertFalse(AgentScenePolicy.sameControl(item, item("发送"), node(1, 10, true), node(1, 10, true)));
        assertFalse(AgentScenePolicy.sameControl(item, item, node(1, 10, true), node(1, 20, true)));
        assertFalse(AgentScenePolicy.sameControl(item, item, node(1, 10, true), node(2, 10, true)));
        assertFalse(AgentScenePolicy.sameControl(item, item, node(1, 10, true), node(1, 10, false)));
        assertFalse(AgentScenePolicy.sameControl(item, null, node(1, 10, true), node(1, 10, true)));
    }
    @Test public void samePathWithDifferentResourceOrDescriptionIsNotTrusted() {
        JsonObject before = item("搜索"), after = item("搜索"); after.addProperty("resource_id", "app:id/send");
        assertFalse(AgentScenePolicy.sameControl(before, after, node(1, 10, true), node(1, 10, true)));
        after = item("搜索"); after.addProperty("description", "different account");
        assertFalse(AgentScenePolicy.sameControl(before, after, node(1, 10, true), node(1, 10, true)));
    }
    @Test public void idleContentIgnoresBoundsIdsFocusAndClockButNotNewMessages() {
        JsonArray before = new JsonArray(), after = new JsonArray();
        JsonObject old = item("Hello"), current = item("Hello");
        old.addProperty("id", "e1"); current.addProperty("id", "e7"); current.addProperty("focused", true);
        current.addProperty("bounds", "changed layout");
        before.add(old); before.add(item("12:01")); after.add(current); after.add(item("12:02"));
        assertEquals(AgentScenePolicy.contentKey(before), AgentScenePolicy.contentKey(after));
        after.add(item("new incoming message"));
        assertNotEquals(AgentScenePolicy.contentKey(before), AgentScenePolicy.contentKey(after));
    }
}
