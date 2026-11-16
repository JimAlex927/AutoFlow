package com.auto.master;

import static org.junit.Assert.assertTrue;

import com.auto.master.Task.Handler.ResponseHandler.JumpToNextOperationResponseHandler;
import com.auto.master.Task.Handler.ResponseHandler.ResponseHandlerManager;
import com.auto.master.Task.Operation.VariableScriptOperation;

import org.junit.Test;

public class ResponseHandlerManagerTest {

    @Test
    public void agentIsRegisteredAndUsesSuccessFailureRouting() {
        assertTrue(com.auto.master.Task.Handler.OperationHandler.OperationHandlerManager.createOperation(33)
                instanceof com.auto.master.Task.Operation.AgentOperation);
        assertTrue(com.auto.master.Task.Handler.OperationHandler.OperationHandlerManager.resolveTypeCode("agent") == 33);
        assertTrue(ResponseHandlerManager.getResponseHandler(com.auto.master.Task.Operation.AgentOperation.class, 1)
                instanceof com.auto.master.Task.Handler.ResponseHandler.ColorMatchResponseHandler);
    }

    @Test
    public void variableScriptUsesJumpToNextResponseHandler() {
        assertTrue(
                ResponseHandlerManager.getResponseHandler(VariableScriptOperation.class, 1)
                        instanceof JumpToNextOperationResponseHandler
        );
    }
}
