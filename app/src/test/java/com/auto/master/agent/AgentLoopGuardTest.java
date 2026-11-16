package com.auto.master.agent;

import org.junit.Test;
import static org.junit.Assert.*;

public class AgentLoopGuardTest {
    @Test public void detectsClickBackCycleBeforeThirdRoundCompletes() {
        AgentLoopGuard guard = new AgentLoopGuard();
        for (String key : new String[]{"list:tap:friend", "chat:back", "list:tap:friend", "chat:back", "list:tap:friend"}) {
            assertFalse(guard.wouldRepeatCycle(key)); guard.record(key, key.contains("back") ? "back" : "tap");
        }
        assertTrue(guard.wouldRepeatCycle("chat:back"));
    }
    @Test public void differentContactsOrPagesAreNotTheSameCycle() {
        AgentLoopGuard guard = new AgentLoopGuard();
        for (int i = 0; i < 8; i++) {
            String key = i % 2 == 0 ? "list:tap:contact" + i : "chat:" + i + ":back";
            assertFalse(guard.wouldRepeatCycle(key)); guard.record(key, "tap");
        }
    }
    @Test public void actualInputResetsNavigationCycleHistory() {
        AgentLoopGuard guard = new AgentLoopGuard();
        for (String key : new String[]{"a", "b", "a", "b"}) guard.record(key, "tap");
        guard.record("typed", "input_text");
        guard.record("a", "tap");
        assertFalse(guard.wouldRepeatCycle("b"));
    }
    @Test public void detectsThreeAndFourStepCyclesWithBoundedHistory() {
        for (int period : new int[]{3, 4}) {
            AgentLoopGuard guard = new AgentLoopGuard();
            for (int i = 0; i < period * 3 - 1; i++) guard.record("state-action-" + i % period, "tap");
            assertTrue(guard.wouldRepeatCycle("state-action-" + (period - 1)));
        }
    }
}
