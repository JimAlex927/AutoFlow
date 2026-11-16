package com.auto.master.agent;

import com.google.gson.*;
import java.util.Locale;

/** Recovery classification only; never authorizes an action or replaces execution guards. */
public final class AgentRecoveryPolicy {
    public static final String OBSERVE = "reobserve", REVIEW = "review";
    private AgentRecoveryPolicy() {}

    public static boolean navigationTool(String tool) {
        return "back".equals(tool) || "home".equals(tool) || "launch_app".equals(tool)
                || "swipe".equals(tool) || "wait".equals(tool) || "input_text".equals(tool);
    }

    public static boolean requiresReview(AgentContinuousState state) {
        if (!state.pendingAction) return false;
        if (REVIEW.equals(state.pendingRisk) || "submission".equals(state.pendingTool)) return true;
        if (OBSERVE.equals(state.pendingRisk) || navigationTool(state.pendingTool)) return false;
        // Legacy taps have no target metadata. Do not guess that they were not Send.
        return true;
    }

    public static String classify(AgentEngine.Action action, AgentEngine.Observation observation) {
        if (navigationTool(action.tool)) return OBSERVE;
        if (!"tap".equals(action.tool) || action.element_id == null) return REVIEW;
        try {
            JsonArray nodes = JsonParser.parseString(observation.description).getAsJsonObject().getAsJsonArray("elements");
            if (nodes == null) return REVIEW;
            for (JsonElement element : nodes) {
                JsonObject node = element.getAsJsonObject();
                if (!action.element_id.equals(value(node, "id"))) continue;
                String text = value(node, "text").trim();
                String description = value(node, "description").trim();
                String id = value(node, "resource_id").toLowerCase(Locale.ROOT);
                if (sensitive(text) || sensitive(description)
                        || id.matches(".*(send|submit|publish|confirm|pay|delete).*")) return REVIEW;
                if (node.has("editable") && node.get("editable").getAsBoolean()) return OBSERVE;
                // A labelled, non-submission UI target can be re-observed, not blindly replayed.
                return (text + description).matches("(?s).*[\\p{L}\\p{N}].*") ? OBSERVE : REVIEW;
            }
        } catch (RuntimeException ignored) { /* Malformed/empty metadata remains conservative. */ }
        return REVIEW;
    }

    private static boolean sensitive(String label) {
        return label.toLowerCase(Locale.ROOT).matches(".*(发送|发表|发布|提交|确认|确定|支付|付款|购买|删除|转账|授权|允许|同意|send|submit|publish|confirm|post|pay|delete|purchase|allow|agree).*");
    }
    private static String value(JsonObject node, String key) {
        JsonElement value = node.get(key);
        return value == null || value.isJsonNull() ? "" : value.getAsString();
    }
}
