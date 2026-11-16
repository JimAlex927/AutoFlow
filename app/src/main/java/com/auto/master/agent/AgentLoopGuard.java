package com.auto.master.agent;

import java.util.ArrayList;
import java.util.List;

/** Detect repeated multi-step state/action cycles, not only consecutive identical actions. */
public final class AgentLoopGuard {
    private final List<String> executed = new ArrayList<>();

    public boolean wouldRepeatCycle(String next) {
        List<String> sequence = new ArrayList<>(executed);
        sequence.add(next);
        for (int period = 2; period <= 4; period++) {
            int length = period * 3;
            if (sequence.size() < length) continue;
            int start = sequence.size() - length;
            boolean repeated = true;
            for (int i = period; i < length; i++) {
                if (!sequence.get(start + i).equals(sequence.get(start + i % period))) { repeated = false; break; }
            }
            if (repeated) return true;
        }
        return false;
    }

    public void record(String key, String tool) {
        if ("input_text".equals(tool)) { executed.clear(); return; }
        if ("wait".equals(tool)) return;
        executed.add(key);
        if (executed.size() > 12) executed.remove(0);
    }
}
