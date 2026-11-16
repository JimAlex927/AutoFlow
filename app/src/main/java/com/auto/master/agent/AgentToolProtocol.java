package com.auto.master.agent;

import com.google.gson.*;

/** Wire protocol only. Both transports share the same strict action validation/executor. */
final class AgentToolProtocol {
    static final String FUNCTION = "device_action";
    enum Mode { TOOLS, JSON, TEXT }

    static void configure(JsonObject request, Mode mode) {
        configure(request, mode, false);
    }

    static void configure(JsonObject request, Mode mode, boolean continuous) {
        request.remove("tools");
        request.remove("tool_choice");
        request.remove("parallel_tool_calls");
        request.remove("response_format");
        if (mode == Mode.TEXT) return;
        if (mode == Mode.JSON) {
            JsonObject format = new JsonObject(); format.addProperty("type", "json_object");
            request.add("response_format", format);
            return;
        }
        JsonObject properties = new JsonObject();
        for (String name : new String[]{"tool", "observation_id", "element_id", "package_name", "text",
                "summary", "reason_code", "target", "memory"}) properties.add(name, type("string"));
        JsonArray names = new JsonArray();
        for (String name : new String[]{"tap", "long_press", "swipe", "input_text", "back", "home",
                "launch_app", "wait", "finish", "request_user"}) names.add(name);
        if (continuous) { names.add("wait_for_change"); names.add("finish_task"); }
        properties.getAsJsonObject("tool").add("enum", names);
        properties.getAsJsonObject("observation_id").addProperty("description", "Copy the exact ID from the current observation.");
        properties.getAsJsonObject("element_id").addProperty("description", "Current observed element ID. Prefer for tap/long_press; input_text uses this OR target=focused.");
        properties.getAsJsonObject("memory").addProperty("description", "Concise facts for the next round, not reasoning; required before continuous waiting. Prefer <=600 characters.");
        properties.getAsJsonObject("summary").addProperty("description", "Brief Chinese outcome or specific reason user intervention is needed; omit private text and credentials.");
        for (String name : new String[]{"x", "y", "end_x", "end_y"}) {
            JsonObject coordinate = type("number");
            coordinate.addProperty("minimum", 0); coordinate.addProperty("maximum", 1);
            properties.add(name, coordinate);
        }
        JsonObject duration = type("integer"); duration.addProperty("minimum", 0); duration.addProperty("maximum", 300000);
        properties.add("duration_ms", duration); properties.add("result", type("object"));
        JsonObject schema = type("object"); schema.add("properties", properties);
        schema.addProperty("additionalProperties", false);
        JsonArray required = new JsonArray(); required.add("tool"); required.add("observation_id"); schema.add("required", required);
        JsonObject function = new JsonObject(); function.addProperty("name", FUNCTION);
        function.addProperty("description", "Choose exactly one Android action or task outcome using the current observation. Omit unused fields.");
        function.add("parameters", schema);
        JsonObject tool = type("function"); tool.add("function", function);
        JsonArray tools = new JsonArray(); tools.add(tool); request.add("tools", tools);
        JsonObject choice = type("function"), selected = new JsonObject(); selected.addProperty("name", FUNCTION);
        choice.add("function", selected); request.add("tool_choice", choice);
        request.addProperty("parallel_tool_calls", false);
    }

    static boolean explicitlyUnsupported(Mode mode, String error) {
        String lower = error.toLowerCase(java.util.Locale.ROOT);
        boolean unsupported = lower.contains("not support") || lower.contains("unsupported") || lower.contains("unknown")
                || lower.contains("unrecognized") || lower.contains("不支持");
        if (!unsupported) return false;
        return mode == Mode.TOOLS ? lower.contains("tools") || lower.contains("tool_choice")
                || lower.contains("parallel_tool_calls") || lower.contains("function calling")
                : mode == Mode.JSON && (lower.contains("response_format") || lower.contains("json_object"));
    }

    static AgentEngine.Action parseCall(JsonObject message) throws Exception {
        JsonArray calls = message.getAsJsonArray("tool_calls");
        if (calls == null || calls.size() != 1) throw new IllegalArgumentException();
        JsonObject call = calls.get(0).getAsJsonObject();
        if (!"function".equals(call.get("type").getAsString())) throw new IllegalArgumentException();
        JsonObject function = call.getAsJsonObject("function");
        if (!FUNCTION.equals(function.get("name").getAsString())) throw new IllegalArgumentException();
        JsonElement arguments = function.get("arguments");
        if (!arguments.isJsonPrimitive() || !arguments.getAsJsonPrimitive().isString()) throw new IllegalArgumentException();
        // Native arguments must be JSON, not code fences or a convenient object extracted from prose.
        AgentJsonProtocol.object(arguments.getAsString());
        return AgentJsonProtocol.action(arguments.getAsString());
    }

    private static JsonObject type(String name) { JsonObject object = new JsonObject(); object.addProperty("type", name); return object; }
    private AgentToolProtocol() {}
}
