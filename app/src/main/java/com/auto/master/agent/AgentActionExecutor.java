package com.auto.master.agent;

import com.google.gson.JsonObject;

/** One dispatch boundary. Only a typed pre-dispatch rejection is safe to replan. */
final class AgentActionExecutor {
    static final class NotDispatched extends AgentEngine.AgentFailure {
        final String code;
        NotDispatched(String code, String message) { super(message); this.code = code; }
    }

    static final class Outcome {
        final boolean dispatched;
        final String code, feedback;
        Outcome(boolean dispatched, String code, String feedback) {
            this.dispatched = dispatched; this.code = code; this.feedback = feedback;
        }
        String history(AgentEngine.Action action) {
            JsonObject result = new JsonObject();
            result.addProperty("status", dispatched ? "dispatched" : "not_dispatched");
            result.addProperty("code", code);
            result.addProperty("feedback", feedback);
            // Deliberately omit input content, screenshot and provider reasoning.
            return AgentEngine.StepEvent.details(action) + " | " + result;
        }
    }

    Outcome execute(AgentEngine.Environment environment, AgentEngine.Action action,
                    AgentEngine.Observation observation, AgentContinuousOptions continuous) throws Exception {
        if (continuous != null && !"wait".equals(action.tool)) {
            continuous.state.pendingAction = true;
            continuous.state.pendingTool = action.tool;
            continuous.state.pendingRisk = AgentRecoveryPolicy.classify(action, observation);
            continuous.save();
        }
        try {
            return new Outcome(true, "accepted", environment.execute(action, observation));
        } catch (NotDispatched rejected) {
            if (continuous != null) {
                continuous.state.pendingAction = false;
                continuous.state.pendingTool = "";
                continuous.state.pendingRisk = "";
                continuous.save();
            }
            return new Outcome(false, rejected.code, rejected.getMessage());
        }
        // Unknown exceptions, callback timeouts and uncertain submissions never become retries.
    }
}
