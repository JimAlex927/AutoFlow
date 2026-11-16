package com.auto.master.agent;

import com.google.gson.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class AgentModelClientTest {
    @Test public void strictActionParserRejectsProseBatchesDuplicateKeysAndWrongFieldTypes() {
        for (String content : new String[]{
                "Here is the action: {\"tool\":\"finish\",\"observation_id\":\"o1\"}",
                "{\"tool\":\"finish\",\"tool\":\"tap\",\"observation_id\":\"o1\"}",
                "{\"tool\":\"finish\",\"observation_id\":\"o1\"} {}",
                "{tool:'finish',observation_id:'o1'}", "[{\"tool\":\"finish\",\"observation_id\":\"o1\"}]",
                "{\"tool\":7,\"observation_id\":\"o1\"}",
                "{\"tool\":\"wait\",\"observation_id\":\"o1\",\"duration_ms\":1.5}",
                "{\"tool\":\"tap\",\"observation_id\":\"o1\",\"x\":\"0.5\"}",
                "{\"tool\":\"finish\",\"observation_id\":\"o1\",\"reasoning\":\"private secret\"}"}) {
            try { AgentModelClient.parseCompletion(completion(content, "stop")); fail(content); }
            catch (AgentEngine.ProtocolFailure expected) { assertFalse(expected.getMessage().contains("private secret")); }
            catch (Exception wrongType) { throw new AssertionError(wrongType); }
        }
    }
    @Test public void acceptsTextBlockContentWithoutExecutingMultipleActions() throws Exception {
        com.google.gson.JsonObject response = com.google.gson.JsonParser.parseString(completion("", "stop")).getAsJsonObject();
        com.google.gson.JsonObject block = new com.google.gson.JsonObject(); block.addProperty("type", "text");
        block.addProperty("text", "{\"tool\":\"finish\",\"observation_id\":\"o1\"}");
        com.google.gson.JsonArray blocks = new com.google.gson.JsonArray(); blocks.add(block);
        response.getAsJsonArray("choices").get(0).getAsJsonObject().getAsJsonObject("message").add("content", blocks);
        assertEquals("finish", AgentModelClient.parseCompletion(response.toString()).tool);
    }
    @Test public void jsonModeFallbackRequiresExplicitUnsupportedFormatError() {
        assertTrue(AgentModelClient.rejectsJsonMode("response_format is not supported by this model"));
        assertTrue(AgentModelClient.rejectsJsonMode("Unknown parameter: response_format"));
        assertFalse(AgentModelClient.rejectsJsonMode("invalid API key"));
        assertFalse(AgentModelClient.rejectsJsonMode("invalid request parameter max_tokens"));
        assertFalse(AgentModelClient.rejectsJsonMode("response_format must be an object"));
    }
    @Test public void truncatedOutputHasActionableControlledReason() {
        try { AgentModelClient.parseCompletion(completion("private secret truncated", "length")); fail(); }
        catch (AgentEngine.AgentFailure expected) { assertTrue(expected.getMessage().contains("截断")); assertFalse(expected.getMessage().contains("secret")); }
    }
    @Test public void continuousModeDistinguishesRoundAndTaskAndRequiresBoundedMemory() {
        String prompt = AgentModelClient.instructions(true, true, false);
        assertTrue(prompt.contains("finish ends ONLY the current round"));
        assertTrue(prompt.contains("finish_task ONLY"));
        assertTrue(prompt.contains("wait_for_change"));
        assertTrue(prompt.contains("REQUIRED and nonempty"));
        assertTrue(prompt.contains("explicitly specifies the recipient and content"));
    }
    @Test public void contextualReplyPermissionIsSeparateAndRequiresFullAccessAndContinuousMode() {
        String prompt = AgentModelClient.instructions(true, true, true);
        assertTrue(prompt.contains("Missing verbatim content alone is NOT a reason to hand off"));
        assertFalse(prompt.contains("missing content"));
        assertTrue(prompt.contains("verified conversation"));
        assertFalse(AgentModelClient.instructions(false, true, true).contains("authorization is enabled locally"));
        assertFalse(AgentModelClient.instructions(true, false, true).contains("authorization is enabled locally"));
    }
    private String completion(String content, String reason) {
        JsonObject message = new JsonObject(); message.addProperty("content", content);
        JsonObject choice = new JsonObject(); choice.add("message", message); choice.addProperty("finish_reason", reason);
        JsonArray choices = new JsonArray(); choices.add(choice);
        JsonObject response = new JsonObject(); response.add("choices", choices);
        return response.toString();
    }
    @Test public void parsesPlainJsonAndCodeFence() throws Exception {
        String action = "{\"tool\":\"finish\",\"observation_id\":\"o1\",\"result\":{\"title\":\"ok\"}}";
        AgentEngine.Action a = AgentModelClient.parseCompletion(completion(action, "stop"));
        a.validate("o1"); assertEquals("ok", a.result.get("title").getAsString());
        a = AgentModelClient.parseCompletion(completion("```json\n" + action + "\n```", "stop"));
        assertEquals("finish", a.tool);
    }
    @Test public void rejectsTruncationToolCallsAndNonObjectContentWithoutLeakingContent() {
        for (String raw : new String[]{completion("{}", "length"), completion("{}", "tool_calls"),
                completion("private secret value", "stop"), completion("null", "stop"),
                completion("[]", "stop"), "{}"}) {
            try { AgentModelClient.parseCompletion(raw); fail(); }
            catch (Exception expected) { assertFalse(expected.getMessage().contains("secret")); }
        }
    }
    @Test public void closedClientNeverStartsNetworkRequest() throws Exception {
        AgentProfileStore.Profile profile = new AgentProfileStore.Profile();
        profile.baseUrl = "https://not-contacted.invalid/v1";
        AgentModelClient client = new AgentModelClient(profile, () -> 0L);
        client.close();
        try {
            client.decide("test", new AgentEngine.Observation("o1", "s", "{}", null), java.util.Collections.emptyList());
            fail();
        } catch (InterruptedException expected) { /* No socket should be opened. */ }
    }

    @Test public void fullAccessAllowsSpecificallyAuthorizedOrdinaryMessagingWithoutBlanketHandoff() {
        String prompt = AgentModelClient.instructions(true);
        assertTrue(prompt.contains("Execution mode: FULL_ACCESS"));
        assertTrue(prompt.contains("explicitly specifies the recipient and content"));
        assertTrue(prompt.contains("do not request handoff solely"));
        assertTrue(prompt.contains("Never invent a recipient/content or send twice"));
        assertFalse(prompt.contains("Never enter passwords, bypass login/captcha, pay, send messages"));
        assertFalse(prompt.contains("reason_code=message_confirmation"));
    }

    @Test public void bothModesRequireActualRecipientVerificationAndConcreteHandoffReason() {
        assertTrue(AgentModelClient.instructions(false).contains("Execution mode: STEP_APPROVAL"));
        assertTrue(AgentModelClient.instructions(false).contains("reason_code=message_confirmation"));
        for (boolean full : new boolean[]{false, true}) {
            String prompt = AgentModelClient.instructions(full);
            assertTrue(prompt.contains("Verify the conversation title/recipient"));
            assertTrue(prompt.contains("reason_code"));
            assertTrue(prompt.contains("not private reasoning"));
        }
    }

    @Test public void modelIsToldHowToTypeWhenChatAccessibilityTreeIsEmpty() {
        String prompt = AgentModelClient.instructions(true);
        assertTrue(prompt.contains("target=focused"));
        assertTrue(prompt.contains("input_capabilities.focused_ready=true"));
        assertTrue(prompt.contains("do not back out solely because elements is empty"));
    }
}
