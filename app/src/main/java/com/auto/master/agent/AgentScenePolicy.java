package com.auto.master.agent;

import com.google.gson.*;
import java.util.Objects;

/** Compare the chosen control, not an unrelated advertising/countdown region. */
public final class AgentScenePolicy {
    private AgentScenePolicy() {}
    public static boolean sameIdentity(JsonObject before, JsonObject after,
                                       AgentNodeActionTargets.Node oldNode, AgentNodeActionTargets.Node newNode) {
        if (before == null || after == null || oldNode == null || newNode == null) return false;
        if (!Objects.equals(oldNode.packageName, newNode.packageName) || oldNode.windowId != newNode.windowId
                || !newNode.visible || !newNode.enabled || newNode.password) return false;
        for (String key : new String[]{"text", "description", "class", "resource_id", "editable", "can_set_text"}) {
            if (!Objects.equals(before.get(key), after.get(key))) return false;
        }
        return true;
    }
    public static boolean sameControl(JsonObject before, JsonObject after,
                                      AgentNodeActionTargets.Node oldNode, AgentNodeActionTargets.Node newNode) {
        if (before == null || after == null || oldNode == null || newNode == null) return false;
        if (!Objects.equals(oldNode.packageName, newNode.packageName) || oldNode.windowId != newNode.windowId
                || oldNode.left != newNode.left || oldNode.top != newNode.top || oldNode.right != newNode.right
                || oldNode.bottom != newNode.bottom || !newNode.visible || !newNode.enabled || newNode.password
                || oldNode.click != newNode.click || oldNode.longClick != newNode.longClick) return false;
        for (String key : new String[]{"text", "description", "class", "resource_id", "editable", "can_set_text"}) {
            if (!Objects.equals(before.get(key), after.get(key))) return false;
        }
        return true;
    }
    public static String contentKey(JsonArray nodes) {
        JsonArray content = new JsonArray();
        for (JsonElement element : nodes) {
            JsonObject node = element.getAsJsonObject();
            String text = value(node, "text"), description = value(node, "description");
            if (clock(text)) text = "";
            if (clock(description)) description = "";
            if (text.isEmpty() && description.isEmpty()) continue;
            JsonArray item = new JsonArray();
            item.add(value(node, "class")); item.add(value(node, "resource_id")); item.add(text); item.add(description);
            content.add(item);
        }
        return content.toString();
    }
    private static boolean clock(String value) { return value.matches("\\d{1,2}:\\d{2}(?::\\d{2})?"); }
    private static String value(JsonObject node, String key) {
        JsonElement value = node.get(key); return value == null || value.isJsonNull() ? "" : value.getAsString();
    }
}
