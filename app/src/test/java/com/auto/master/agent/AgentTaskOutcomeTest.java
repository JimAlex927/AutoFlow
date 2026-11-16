package com.auto.master.agent;

import org.junit.Test;
import java.util.Arrays;
import java.util.Collections;
import static org.junit.Assert.*;

public class AgentTaskOutcomeTest {
    @Test public void handlerSuccessDoesNotMeanTaskSucceededWhenHumanHelpIsNeeded() {
        String line = AgentTaskOutcome.doneLine("agent", "needs_user", true, 1234);
        assertTrue(line.contains("agent_status=needs_user"));
        assertTrue(line.contains("task_completed=false"));
        assertTrue(line.contains("handler_ok=true"));
        assertTrue(line.contains("需要人工接管"));
        assertFalse(line.contains("success=true"));
    }

    @Test public void onlyCompletedTaskAndSuccessfulHandlerCanReportTaskCompleted() {
        assertTrue(AgentTaskOutcome.doneLine("a", "completed", true, 0).contains("task_completed=true"));
        assertTrue(AgentTaskOutcome.doneLine("a", "completed", false, 0).contains("task_completed=false"));
        for (String status : new String[]{"cancelled", "failed", "", "unknown"}) {
            assertTrue(AgentTaskOutcome.doneLine("a", status, true, 0).contains("task_completed=false"));
        }
    }

    @Test public void handoffReasonIsBoundedAndKnownInputBodiesAndTokensAreHidden() {
        String reason = AgentTaskOutcome.reasonForLog("对象不明确\n输入为 secret body；Bearer token-not-real；sk-testkeyvalue123",
                Arrays.asList("secret body", "secret"));
        assertTrue(reason.contains("对象不明确"));
        assertFalse(reason.contains("secret"));
        assertFalse(reason.contains("token-not-real"));
        assertFalse(reason.contains("testkeyvalue123"));
        assertFalse(reason.contains("\n"));
        assertEquals(400, AgentTaskOutcome.reasonForLog(new String(new char[1000]).replace('\0', 'a'), Collections.emptyList()).length());
    }

    @Test public void missingReasonIsExplicitInsteadOfInvented() {
        assertTrue(AgentTaskOutcome.reasonForLog(null, Collections.emptyList()).contains("未提供"));
    }
}
