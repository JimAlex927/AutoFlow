package com.auto.master.agent;

/** Pure access decisions, shared by execution and tests. Full Access is not root/system permission. */
public final class AgentAccessPolicy {
    private AgentAccessPolicy() {}

    public static boolean canOperateForeground(String tool, boolean fullAccess, boolean appAllowed) {
        return fullAccess || appAllowed || "home".equals(tool);
    }

    public static boolean requiresApproval(String tool, boolean fullAccess) {
        return !fullAccess && !"wait".equals(tool);
    }
}
