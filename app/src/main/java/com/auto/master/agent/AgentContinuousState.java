package com.auto.master.agent;

import java.util.ArrayList;
import java.util.List;

/** Bounded, device-local checkpoint. Never contains screenshots or executable actions. */
public final class AgentContinuousState {
    public String memory = "";
    public List<String> history = new ArrayList<>();
    public boolean pendingAction;
    public String pendingTool = "";
    public String pendingRisk = "";
    public String waitingFingerprint = "";
    public int rounds;

    public void normalize() {
        if (memory == null) memory = "";
        if (memory.length() > 4000) memory = memory.substring(0, 4000);
        if (history == null) history = new ArrayList<>();
        history.removeIf(s -> s == null);
        while (history.size() > 12) history.remove(0);
        for (int i = 0; i < history.size(); i++) {
            String value = history.get(i);
            if (value.length() > 1200) history.set(i, value.substring(0, 1200));
        }
        if (pendingTool == null || !pendingTool.matches("[a-z_]{1,32}")) pendingTool = "";
        if (!AgentRecoveryPolicy.OBSERVE.equals(pendingRisk) && !AgentRecoveryPolicy.REVIEW.equals(pendingRisk)) pendingRisk = "";
        if (waitingFingerprint == null || !waitingFingerprint.matches("[a-f0-9]{64}")) waitingFingerprint = "";
        rounds = Math.max(0, rounds);
    }
}
