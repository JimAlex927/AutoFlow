package com.auto.master.agent;

import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;

/** Keep focused/editable controls even when message history fills the observation budget. */
public final class AgentObservationSelector {
    private AgentObservationSelector() {}
    public static List<JsonObject> select(List<JsonObject> candidates, int limit) {
        List<Integer> selected = new ArrayList<>();
        for (int i = 0; i < candidates.size(); i++) {
            if (selected.size() < limit) { selected.add(i); continue; }
            int replace = -1, lowest = priority(candidates.get(i));
            for (int j = selected.size() - 1; j >= 0; j--) {
                int priority = priority(candidates.get(selected.get(j)));
                if (priority < lowest) { lowest = priority; replace = j; }
            }
            if (replace >= 0) selected.set(replace, i);
        }
        java.util.Collections.sort(selected);
        List<JsonObject> result = new ArrayList<>();
        for (int index : selected) result.add(candidates.get(index));
        return result;
    }
    private static int priority(JsonObject node) {
        if (yes(node, "focused")) return 100;
        if (yes(node, "editable") || yes(node, "can_set_text")) return 90;
        if (yes(node, "supports_click") || yes(node, "supports_long_click")) return 20;
        return 10;
    }
    private static boolean yes(JsonObject node, String key) { return node.has(key) && node.get(key).getAsBoolean(); }
}
