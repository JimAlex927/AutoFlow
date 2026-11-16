package com.auto.master.agent;

import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/** Ordinary script handlers share the device; an Agent reserves it exclusively for its run. */
public final class DeviceInteractionGate {
    private static final ReentrantReadWriteLock LOCK = new ReentrantReadWriteLock(true);
    private DeviceInteractionGate() {}
    public static Lock forOperation(boolean agent) { return agent ? LOCK.writeLock() : LOCK.readLock(); }
    public static boolean hasAgentLease() { return LOCK.isWriteLockedByCurrentThread(); }
}
