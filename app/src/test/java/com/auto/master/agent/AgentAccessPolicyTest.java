package com.auto.master.agent;

import org.junit.Test;
import static org.junit.Assert.*;

public class AgentAccessPolicyTest {
    @Test public void fullAccessAllowsBackFromAppsOutsideTheList() {
        assertTrue(AgentAccessPolicy.canOperateForeground("back", true, false));
        assertTrue(AgentAccessPolicy.canOperateForeground("back", true, true));
        assertFalse(AgentAccessPolicy.canOperateForeground("back", false, false));
        assertTrue(AgentAccessPolicy.canOperateForeground("back", false, true));
    }

    @Test public void fullAccessRemovesAppScopeForAllToolsWhileNormalModeKeepsIt() {
        assertTrue(AgentAccessPolicy.canOperateForeground("home", false, false));
        assertTrue(AgentAccessPolicy.canOperateForeground("home", true, false));
        for (String tool : new String[]{"tap", "long_press", "swipe", "input_text", "launch_app"}) {
            assertTrue(tool, AgentAccessPolicy.canOperateForeground(tool, true, false));
            assertFalse(tool, AgentAccessPolicy.canOperateForeground(tool, false, false));
            assertTrue(tool, AgentAccessPolicy.canOperateForeground(tool, true, true));
        }
    }

    @Test public void fullAccessSkipsStepConfirmationButNormalModeKeepsIt() {
        for (String tool : new String[]{"tap", "long_press", "swipe", "input_text", "back", "home", "launch_app"}) {
            assertFalse(tool, AgentAccessPolicy.requiresApproval(tool, true));
            assertTrue(tool, AgentAccessPolicy.requiresApproval(tool, false));
        }
        assertFalse(AgentAccessPolicy.requiresApproval("wait", false));
    }
}
