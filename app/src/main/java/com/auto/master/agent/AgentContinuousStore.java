package com.auto.master.agent;

import android.content.Context;
import android.content.SharedPreferences;
import com.google.gson.Gson;
import java.util.Map;
import java.util.TreeMap;

/** Checkpoints are encrypted and excluded from backup, and never exported in a project. */
public final class AgentContinuousStore {
    private final SharedPreferences preferences;
    public AgentContinuousStore(Context context) {
        preferences = context.getSharedPreferences("agent_continuous_v1", Context.MODE_PRIVATE);
    }
    public static String definition(Map<String, Object> input) {
        TreeMap<String, String> values = new TreeMap<>();
        for (String key : input.keySet()) if (key.startsWith("AGENT_")) {
            Object value = input.get(key);
            values.put(key, value instanceof Number
                    ? new java.math.BigDecimal(value.toString()).stripTrailingZeros().toPlainString() : String.valueOf(value));
        }
        return new Gson().toJson(values);
    }
    /** Budget/output/poll changes don't erase the task's already-processed-message memory. */
    public static String memoryDefinition(Map<String, Object> input) {
        Map<String, Object> scope = new TreeMap<>();
        for (String key : new String[]{"AGENT_PROMPT", "AGENT_PROFILE", "AGENT_PACKAGES", "AGENT_VISION",
                "AGENT_FULL_ACCESS", "AGENT_GENERATED_REPLIES", "AGENT_CONTINUOUS"}) {
            if (input.containsKey(key)) scope.put(key, input.get(key));
        }
        return definition(scope);
    }
    private String key(String nodeId) throws Exception { return AgentProfileStore.digest(nodeId); }
    public AgentContinuousState load(String nodeId, String definition) throws Exception {
        String value = preferences.getString(key(nodeId), null);
        if (value == null) return new AgentContinuousState();
        com.google.gson.JsonObject envelope = com.google.gson.JsonParser.parseString(AgentProfileStore.decrypt(value)).getAsJsonObject();
        AgentContinuousState state = new Gson().fromJson(envelope.get("state"), AgentContinuousState.class);
        if (state == null) throw new IllegalStateException("检查点不可读");
        state.normalize();
        if (!AgentProfileStore.digest(definition).equals(envelope.get("definition").getAsString())) {
            // A changed task must not hide an unresolved side effect from the previous task.
            AgentContinuousState changed = new AgentContinuousState();
            changed.pendingAction = state.pendingAction;
            changed.pendingTool = state.pendingTool;
            changed.pendingRisk = state.pendingRisk;
            return changed;
        }
        return state;
    }
    public void save(String nodeId, String definition, AgentContinuousState state) throws Exception {
        state.normalize();
        com.google.gson.JsonObject envelope = new com.google.gson.JsonObject();
        envelope.addProperty("definition", AgentProfileStore.digest(definition));
        envelope.add("state", new Gson().toJsonTree(state));
        if (!preferences.edit().putString(key(nodeId), AgentProfileStore.encrypt(envelope.toString())).commit()) {
            throw new IllegalStateException("检查点写入失败");
        }
    }
    public void clear(String nodeId) throws Exception {
        if (!preferences.edit().remove(key(nodeId)).commit()) throw new IllegalStateException("检查点清除失败");
    }
    public AgentContinuousState inspect(String nodeId) throws Exception {
        String value = preferences.getString(key(nodeId), null);
        if (value == null) return new AgentContinuousState();
        com.google.gson.JsonObject envelope = com.google.gson.JsonParser.parseString(AgentProfileStore.decrypt(value)).getAsJsonObject();
        AgentContinuousState state = new Gson().fromJson(envelope.get("state"), AgentContinuousState.class);
        if (state == null) throw new IllegalStateException("检查点不可读");
        state.normalize();
        return state;
    }
    /** Explicit local human acknowledgement; retains memory, never replays the saved action. */
    public void acknowledge(String nodeId) throws Exception {
        String value = preferences.getString(key(nodeId), null);
        if (value == null) return;
        com.google.gson.JsonObject envelope = com.google.gson.JsonParser.parseString(AgentProfileStore.decrypt(value)).getAsJsonObject();
        AgentContinuousState state = new Gson().fromJson(envelope.get("state"), AgentContinuousState.class);
        if (state == null) throw new IllegalStateException("检查点不可读");
        state.pendingAction = false;
        state.pendingTool = "";
        state.pendingRisk = "";
        state.waitingFingerprint = "";
        state.history.add("用户已在本机人工核实上次动作；从新观察继续，不重复发送或重放旧动作。");
        state.normalize();
        envelope.add("state", new Gson().toJsonTree(state));
        if (!preferences.edit().putString(key(nodeId), AgentProfileStore.encrypt(envelope.toString())).commit()) {
            throw new IllegalStateException("人工确认写入失败");
        }
    }
}
