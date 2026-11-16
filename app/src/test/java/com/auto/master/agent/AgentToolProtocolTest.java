package com.auto.master.agent;

import com.google.gson.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class AgentToolProtocolTest {
    private JsonObject response(String args) {
        JsonObject function = new JsonObject(); function.addProperty("name", "device_action"); function.addProperty("arguments", args);
        JsonObject call = new JsonObject(); call.addProperty("type", "function"); call.addProperty("id", "c1"); call.add("function", function);
        JsonArray calls = new JsonArray(); calls.add(call);
        JsonObject message = new JsonObject(); message.add("tool_calls", calls); message.addProperty("content", "private narration, never execute or log");
        JsonObject choice = new JsonObject(); choice.add("message", message); choice.addProperty("finish_reason", "tool_calls");
        JsonArray choices = new JsonArray(); choices.add(choice); JsonObject response = new JsonObject(); response.add("choices", choices); return response;
    }
    @Test public void nativeCallUsesSameActionAndIgnoresNonActionNarration() throws Exception {
        AgentEngine.Action action = AgentModelClient.parseCompletion(response("{\"tool\":\"tap\",\"observation_id\":\"o1\",\"element_id\":\"e3\"}").toString());
        action.validate("o1"); assertEquals("e3", action.element_id); assertNull(action.summary);
    }
    @Test public void rejectsBatchUnknownFunctionDuplicateArgumentsAndIncompleteResult() {
        for (int variant = 0; variant < 5; variant++) {
            JsonObject response = response("{\"tool\":\"finish\",\"observation_id\":\"o1\"}");
            JsonObject choice = response.getAsJsonArray("choices").get(0).getAsJsonObject();
            JsonArray calls = choice.getAsJsonObject("message").getAsJsonArray("tool_calls");
            if (variant == 0) calls.add(calls.get(0).deepCopy());
            if (variant == 1) calls.get(0).getAsJsonObject().getAsJsonObject("function").addProperty("name", "shell");
            if (variant == 2) calls.get(0).getAsJsonObject().getAsJsonObject("function").addProperty("arguments", "{\"tool\":\"tap\",\"tool\":\"finish\",\"observation_id\":\"o1\"}");
            if (variant == 3) choice.addProperty("finish_reason", "length");
            if (variant == 4) calls.get(0).getAsJsonObject().getAsJsonObject("function").addProperty("arguments", "```json\n{}\n```");
            try { AgentModelClient.parseCompletion(response.toString()); fail("variant=" + variant); }
            catch (AgentEngine.AgentFailure expected) { assertFalse(expected.getMessage().contains("private")); }
        }
    }
    @Test public void compatibilityFallbackIsExplicitAndRemovesPreviousTransportFields() {
        assertTrue(AgentToolProtocol.explicitlyUnsupported(AgentToolProtocol.Mode.TOOLS, "Unknown parameter: tool_choice"));
        assertFalse(AgentToolProtocol.explicitlyUnsupported(AgentToolProtocol.Mode.TOOLS, "Unknown model"));
        assertFalse(AgentToolProtocol.explicitlyUnsupported(AgentToolProtocol.Mode.TOOLS, "tools: invalid schema"));
        JsonObject request = new JsonObject();
        AgentToolProtocol.configure(request, AgentToolProtocol.Mode.TOOLS);
        assertEquals("device_action", request.getAsJsonArray("tools").get(0).getAsJsonObject().getAsJsonObject("function").get("name").getAsString());
        assertFalse(request.get("parallel_tool_calls").getAsBoolean());
        AgentToolProtocol.configure(request, AgentToolProtocol.Mode.JSON);
        assertFalse(request.has("tools")); assertFalse(request.has("tool_choice")); assertFalse(request.has("parallel_tool_calls"));
        assertTrue(request.has("response_format"));
        AgentToolProtocol.configure(request, AgentToolProtocol.Mode.TEXT); assertEquals(0, request.size());
    }
    @Test public void oneShotSchemaDoesNotOfferContinuousOnlyTools() {
        for (boolean continuous : new boolean[]{false, true}) {
            JsonObject request = new JsonObject(); AgentToolProtocol.configure(request, AgentToolProtocol.Mode.TOOLS, continuous);
            JsonArray names = request.getAsJsonArray("tools").get(0).getAsJsonObject().getAsJsonObject("function")
                    .getAsJsonObject("parameters").getAsJsonObject("properties").getAsJsonObject("tool").getAsJsonArray("enum");
            assertEquals(continuous, names.contains(new JsonPrimitive("wait_for_change")));
            assertEquals(continuous, names.contains(new JsonPrimitive("finish_task")));
            assertTrue(names.contains(new JsonPrimitive("finish")));
        }
    }
}
