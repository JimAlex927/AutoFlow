package com.auto.master.agent;

import java.util.HashMap;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class AgentNodeActionTargetsTest {
    private AgentNodeActionTargets.Node node(String path, boolean click, boolean longClick) {
        return new AgentNodeActionTargets.Node(path, "test.app", 7, 0, 0, 200, 100,
                true, true, false, click, longClick);
    }
    private Map<String, AgentNodeActionTargets.Node> tree() {
        Map<String, AgentNodeActionTargets.Node> nodes = new HashMap<>();
        nodes.put("", node("", false, false));
        nodes.put("/0", node("/0", true, true));
        nodes.put("/0/1", node("/0/1", false, false));
        return nodes;
    }

    @Test public void choosesClickableParentForANonClickableContactLabelBeforeDispatch() {
        Map<String, AgentNodeActionTargets.Node> nodes = tree();
        AgentNodeActionTargets.Resolution result = AgentNodeActionTargets.resolve(nodes, "/0/1", false);
        assertNotNull(result);
        assertEquals("/0", result.target.path);
        assertEquals(1, result.parentDepth);
    }

    @Test public void choosesOriginalNodeWhenItSupportsTheRequestedAction() {
        Map<String, AgentNodeActionTargets.Node> nodes = tree();
        nodes.put("/0/1", node("/0/1", true, false));
        assertEquals(0, AgentNodeActionTargets.resolve(nodes, "/0/1", false).parentDepth);
        assertEquals(1, AgentNodeActionTargets.resolve(nodes, "/0/1", true).parentDepth);
    }

    @Test public void choosesNearestAncestorAndNeverSearchesSiblingsOrChildren() {
        Map<String, AgentNodeActionTargets.Node> nodes = tree();
        nodes.put("", node("", true, true));
        assertEquals("/0", AgentNodeActionTargets.resolve(nodes, "/0/1", false).target.path);
        nodes.put("", node("", false, false));
        nodes.put("/0", node("/0", false, false));
        nodes.put("/0/2", node("/0/2", true, true));
        nodes.put("/0/1/0", node("/0/1/0", true, true));
        assertNull(AgentNodeActionTargets.resolve(nodes, "/0/1", false));
    }

    @Test public void cannotEscapeToADifferentPackageOrWindow() {
        for (boolean differentPackage : new boolean[]{false, true}) {
            Map<String, AgentNodeActionTargets.Node> nodes = tree();
            nodes.put("/0", new AgentNodeActionTargets.Node("/0", differentPackage ? "other.app" : "test.app",
                    differentPackage ? 7 : 8, 0, 0, 200, 100, true, true, false, true, true));
            assertNull(AgentNodeActionTargets.resolve(nodes, "/0/1", false));
        }
    }

    @Test public void disabledHiddenOrPasswordTargetsAreNeverPromotedToAnAncestor() {
        for (int unsafe = 0; unsafe < 3; unsafe++) {
            for (String path : new String[]{"/0", "/0/1"}) {
                Map<String, AgentNodeActionTargets.Node> nodes = tree();
                nodes.put("", node("", true, true));
                nodes.put(path, new AgentNodeActionTargets.Node(path, "test.app", 7, 0, 0, 200, 100,
                        unsafe != 0, unsafe != 1, unsafe == 2, true, true));
                assertNull(AgentNodeActionTargets.resolve(nodes, "/0/1", false));
            }
        }
    }

    @Test public void rejectsAncestorsThatDoNotContainTheSelectedElement() {
        Map<String, AgentNodeActionTargets.Node> nodes = tree();
        nodes.put("/0", new AgentNodeActionTargets.Node("/0", "test.app", 7, 300, 300, 500, 500,
                true, true, false, true, true));
        assertNull(AgentNodeActionTargets.resolve(nodes, "/0/1", false));
    }

    @Test public void rejectsMissingSelectedOrIntermediateNodesAndEmptyBounds() {
        Map<String, AgentNodeActionTargets.Node> nodes = tree();
        assertNull(AgentNodeActionTargets.resolve(nodes, "expired", false));
        nodes.remove("/0");
        assertNull(AgentNodeActionTargets.resolve(nodes, "/0/1", false));
        nodes = tree();
        nodes.put("/0/1", new AgentNodeActionTargets.Node("/0/1", "test.app", 7, 0, 0, 0, 0,
                true, true, false, true, true));
        assertNull(AgentNodeActionTargets.resolve(nodes, "/0/1", false));
    }

    @Test public void parentSearchIsBoundedToSixLevels() {
        Map<String, AgentNodeActionTargets.Node> nodes = new HashMap<>();
        String path = "";
        nodes.put(path, node(path, true, true));
        for (int i = 0; i < 7; i++) { path += "/0"; nodes.put(path, node(path, false, false)); }
        assertNull(AgentNodeActionTargets.resolve(nodes, path, false));
        nodes.put("/0", node("/0", true, true));
        AgentNodeActionTargets.Resolution result = AgentNodeActionTargets.resolve(nodes, path, false);
        assertNotNull(result);
        assertEquals(6, result.parentDepth);
    }

    @Test public void longPressDoesNotUseAClickOnlyAncestor() {
        Map<String, AgentNodeActionTargets.Node> nodes = tree();
        nodes.put("/0", node("/0", true, false));
        assertNull(AgentNodeActionTargets.resolve(nodes, "/0/1", true));
    }
}
