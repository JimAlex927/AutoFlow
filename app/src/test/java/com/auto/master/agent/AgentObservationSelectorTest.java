package com.auto.master.agent;

import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class AgentObservationSelectorTest {
    private JsonObject node(int i) {
        JsonObject item = new JsonObject(); item.addProperty("order", i); return item;
    }
    @Test public void inputAtBottomOfLongChatHistorySurvivesThe150NodeBudget() {
        List<JsonObject> nodes = new ArrayList<>();
        for (int i = 0; i < 240; i++) nodes.add(node(i));
        JsonObject editor = node(240); editor.addProperty("can_set_text", true); nodes.add(editor);
        List<JsonObject> selected = AgentObservationSelector.select(nodes, 150);
        assertEquals(150, selected.size()); assertTrue(selected.contains(editor));
        assertEquals(0, selected.get(0).get("order").getAsInt());
    }
    @Test public void focusedAndEditableFieldsOutrankStaticMessageHistory() {
        List<JsonObject> nodes = new ArrayList<>();
        for (int i = 0; i < 20; i++) nodes.add(node(i));
        JsonObject editor = node(20); editor.addProperty("editable", true); nodes.add(editor);
        JsonObject focused = node(21); focused.addProperty("focused", true); nodes.add(focused);
        List<JsonObject> selected = AgentObservationSelector.select(nodes, 3);
        assertTrue(selected.contains(editor)); assertTrue(selected.contains(focused));
    }
    @Test public void selectionPreservesDocumentOrderAndDoesNotInventNodes() {
        List<JsonObject> nodes = new ArrayList<>();
        for (int i = 0; i < 10; i++) nodes.add(node(i));
        assertEquals(nodes, AgentObservationSelector.select(nodes, 150));
        assertTrue(AgentObservationSelector.select(nodes, 0).isEmpty());
    }
}
