package com.auto.master.agent;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.Lock;
import org.junit.Test;
import static org.junit.Assert.*;

public class DeviceInteractionGateTest {
    @Test public void agentExcludesOrdinaryHandlersAndOtherAgents() throws Exception {
        Lock agent = DeviceInteractionGate.forOperation(true);
        agent.lock();
        try {
            assertTrue(DeviceInteractionGate.hasAgentLease());
            AtomicBoolean acquired = new AtomicBoolean();
            Thread other = new Thread(() -> {
                Lock ordinary = DeviceInteractionGate.forOperation(false);
                try {
                    if (ordinary.tryLock(50, TimeUnit.MILLISECONDS)) {
                        try { acquired.set(true); } finally { ordinary.unlock(); }
                    }
                } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            });
            other.start(); other.join(1000);
            assertFalse(other.isAlive()); assertFalse(acquired.get());
        } finally { agent.unlock(); }
        assertFalse(DeviceInteractionGate.hasAgentLease());
    }
}
