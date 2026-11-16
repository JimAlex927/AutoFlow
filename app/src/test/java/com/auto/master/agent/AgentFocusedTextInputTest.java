package com.auto.master.agent;

import org.junit.Test;
import static org.junit.Assert.*;

public class AgentFocusedTextInputTest {
    @Test public void ordinaryTextAndMultilineEditorsAreAllowedButPasswordVariantsAreNot() {
        assertTrue(AgentFocusedTextInput.safeInputType(1));
        assertTrue(AgentFocusedTextInput.safeInputType(1 | 0x20000));
        for (int variation : new int[]{128, 144, 224}) assertFalse(AgentFocusedTextInput.safeInputType(1 | variation));
        assertFalse(AgentFocusedTextInput.safeInputType(2 | 16));
        assertFalse(AgentFocusedTextInput.safeInputType(0));
    }
    @Test public void inputActionCanExplicitlyUseFocusButCannotHaveConflictingTargets() {
        AgentEngine.Action action = new AgentEngine.Action();
        action.tool = "input_text"; action.observation_id = "o"; action.text = "test"; action.target = "focused";
        action.validate("o");
        action.element_id = "e1";
        try { action.validate("o"); fail(); } catch (IllegalArgumentException expected) {}
        action.target = null;
        action.validate("o");
    }
    @Test public void inputWithoutEitherATargetOrTextFailsClearly() {
        AgentEngine.Action action = new AgentEngine.Action();
        action.tool = "input_text"; action.observation_id = "o"; action.text = "test";
        try { action.validate("o"); fail(); } catch (IllegalArgumentException e) { assertTrue(e.getMessage().contains("target=focused")); }
        action.target = "focused"; action.text = "";
        try { action.validate("o"); fail(); } catch (IllegalArgumentException expected) {}
    }
}
