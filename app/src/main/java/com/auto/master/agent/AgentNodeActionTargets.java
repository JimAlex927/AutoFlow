package com.auto.master.agent;

import java.util.Map;

/** Select an actionable ancestor BEFORE dispatch. A rejected/unknown action is never replayed. */
public final class AgentNodeActionTargets {
    private AgentNodeActionTargets() {}
    public static final int MAX_PARENT_DEPTH = 6;

    public static final class Node {
        public final String path, packageName;
        public final int windowId, left, top, right, bottom;
        public final boolean visible, enabled, password, click, longClick;
        public Node(String path, String packageName, int windowId, int left, int top, int right, int bottom,
                    boolean visible, boolean enabled, boolean password, boolean click, boolean longClick) {
            this.path = path; this.packageName = packageName; this.windowId = windowId;
            this.left = left; this.top = top; this.right = right; this.bottom = bottom;
            this.visible = visible; this.enabled = enabled; this.password = password;
            this.click = click; this.longClick = longClick;
        }
        private boolean safe() { return visible && enabled && !password && right > left && bottom > top; }
        private boolean contains(Node child) {
            return left <= child.left && top <= child.top && right >= child.right && bottom >= child.bottom;
        }
    }

    public static final class Resolution {
        public final Node target;
        public final int parentDepth;
        private Resolution(Node target, int parentDepth) { this.target = target; this.parentDepth = parentDepth; }
    }

    public static Resolution resolve(Map<String, Node> nodes, String selectedPath, boolean longPress) {
        Node selected = nodes.get(selectedPath);
        if (selected == null || !selected.safe()) return null;
        String path = selectedPath;
        for (int depth = 0; depth <= MAX_PARENT_DEPTH; depth++) {
            Node candidate = nodes.get(path);
            // All ancestors must be in this observation, enabled, visible and within the same window/app.
            if (candidate == null || !candidate.safe() || candidate.windowId != selected.windowId
                    || !java.util.Objects.equals(candidate.packageName, selected.packageName)
                    || !candidate.contains(selected)) return null;
            if (longPress ? candidate.longClick : candidate.click) return new Resolution(candidate, depth);
            if (path.isEmpty()) break;
            int separator = path.lastIndexOf('/');
            if (separator < 0) break;
            path = path.substring(0, separator);
        }
        return null;
    }
}
