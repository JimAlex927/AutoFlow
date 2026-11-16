package com.auto.master.agent;

import com.google.gson.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class AgentRecoveryPolicyTest {
    private String classify(String tool, String label, String resource, boolean editable) {
        JsonObject node = new JsonObject();
        node.addProperty("id", "e1"); node.addProperty("text", label);
        node.addProperty("resource_id", resource); node.addProperty("editable", editable);
        JsonArray elements = new JsonArray(); elements.add(node);
        JsonObject description = new JsonObject(); description.add("elements", elements);
        AgentEngine.Action action = new AgentEngine.Action(); action.tool = tool; action.element_id = "e1";
        return AgentRecoveryPolicy.classify(action, new AgentEngine.Observation("o1", "screen", description.toString(), null));
    }
    @Test public void ordinaryNavigationAndDraftInputNeedObservationNotManualReset() {
        for (String tool : new String[]{"back", "home", "launch_app", "swipe", "wait", "input_text"}) {
            assertEquals(tool, AgentRecoveryPolicy.OBSERVE, classify(tool, "", "", false));
            AgentContinuousState legacy = new AgentContinuousState(); legacy.pendingAction = true; legacy.pendingTool = tool;
            assertFalse(tool, AgentRecoveryPolicy.requiresReview(legacy));
        }
    }
    @Test public void ordinaryLabelledTapAndEditableFieldCanBeReobserved() {
        assertEquals(AgentRecoveryPolicy.OBSERVE, classify("tap", "通讯录", "", false));
        assertEquals(AgentRecoveryPolicy.OBSERVE, classify("tap", "测试好友", "", false));
        assertEquals(AgentRecoveryPolicy.OBSERVE, classify("tap", "", "", true));
    }
    @Test public void submissionsAndDestructiveButtonsRetainReviewGuard() {
        for (String label : new String[]{"发送", "Send", "确定", "确认发送", "提交", "发布", "删除", "付款", "允许"}) {
            assertEquals(label, AgentRecoveryPolicy.REVIEW, classify("tap", label, "", false));
        }
        assertEquals(AgentRecoveryPolicy.REVIEW, classify("tap", "", "chat:id/send_button", false));
        assertEquals(AgentRecoveryPolicy.REVIEW, classify("tap", "Go", "chat:id/submit", false));
    }
    @Test public void coordinatesMissingMetadataAndUnlabelledIconsRemainConservative() {
        assertEquals(AgentRecoveryPolicy.REVIEW, classify("tap", "", "", false));
        assertEquals(AgentRecoveryPolicy.REVIEW, classify("tap", "➤", "", false));
        assertEquals(AgentRecoveryPolicy.REVIEW, classify("long_press", "测试好友", "", false));
        AgentEngine.Action action = new AgentEngine.Action(); action.tool = "tap";
        assertEquals(AgentRecoveryPolicy.REVIEW, AgentRecoveryPolicy.classify(action,
                new AgentEngine.Observation("o", "screen", "malformed", null)));
    }
    @Test public void legacyUnknownTapAndExplicitSendUncertaintyCannotSilentlyMigrate() {
        AgentContinuousState state = new AgentContinuousState(); state.pendingAction = true;
        for (String tool : new String[]{"tap", "long_press", "submission", ""}) {
            state.pendingTool = tool; assertTrue(AgentRecoveryPolicy.requiresReview(state));
        }
        state.pendingRisk = AgentRecoveryPolicy.OBSERVE; state.pendingTool = "submission";
        assertTrue(AgentRecoveryPolicy.requiresReview(state));
    }
    @Test public void normalizingOldCheckpointsKeepsReviewAndDoesNotInventSafety() {
        AgentContinuousState state = new AgentContinuousState(); state.pendingAction = true;
        state.pendingTool = "tap"; state.pendingRisk = null;
        state.normalize();
        assertEquals("", state.pendingRisk); assertTrue(AgentRecoveryPolicy.requiresReview(state));
        state.pendingRisk = AgentRecoveryPolicy.OBSERVE;
        state.normalize(); assertFalse(AgentRecoveryPolicy.requiresReview(state));
    }
}
