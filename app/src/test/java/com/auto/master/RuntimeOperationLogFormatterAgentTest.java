package com.auto.master;

import com.auto.master.Task.Handler.OperationHandler.RuntimeOperationLogFormatter;
import com.auto.master.Task.Operation.AgentOperation;
import com.auto.master.Task.Operation.OperationContext;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class RuntimeOperationLogFormatterAgentTest {
    @Test public void actualDoneLogUsesAgentOutcomeInsteadOfHandlerSuccess() {
        AgentOperation operation = new AgentOperation();
        operation.setId("agent-test");
        OperationContext context = new OperationContext();
        context.currentResponse = new HashMap<>();
        context.currentResponse.put("agent_status", "needs_user");
        List<String> lines = new ArrayList<>();
        context.runtimeLogSink = lines::add;
        RuntimeOperationLogFormatter.logOperationComplete(operation, context, true, 456);
        assertEquals(1, lines.size());
        assertTrue(lines.get(0).contains("agent_status=needs_user"));
        assertTrue(lines.get(0).contains("task_completed=false"));
        assertFalse(lines.get(0).contains("success=true"));
    }
}
