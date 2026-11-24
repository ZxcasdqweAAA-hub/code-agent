package com.study.tool;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class WorktreePathMappingTest {
    @TempDir Path root;

    @Test void mapsOnlyParentPathsAndKeepsNestedTargetStable() {
        Path parent = root.resolve("project"), target = parent.resolve(".code-agent/worktrees/child");
        var mapping = new WorktreePathMapping(parent, target);
        assertEquals(target, mapping.resolve(parent.toString()));
        assertEquals(target, mapping.resolve(""));
        assertEquals(target.resolve("new/file.txt"), mapping.resolve(parent.resolve("new/file.txt").toString()));
        assertEquals(target.resolve("file.txt"), mapping.resolve("src/../file.txt"));
        assertEquals(target.resolve("file.txt"), mapping.resolve(parent.resolve("src/../file.txt").toString()));
        assertEquals(target.resolve("file.txt"), mapping.resolve(target.resolve("file.txt").toString()));
        assertEquals(target.resolve("file.txt"), mapping.resolve(mapping.resolve(parent.resolve("file.txt").toString()).toString()));
        Path outside = root.resolve("project-other/file.txt");
        assertEquals(outside, mapping.resolve(outside.toString()));
        assertEquals(root.resolve("external.txt"), mapping.resolve(parent.resolve("../external.txt").toString()));
        assertEquals(target.getParent().resolve("external.txt"), mapping.resolve("../external.txt"));
    }

    @Test void mappingsAreIndependentAndRejectInvalidRoots() {
        Path parent = root.resolve("project");
        var first = new WorktreePathMapping(parent, root.resolve("first"));
        var second = new WorktreePathMapping(parent, root.resolve("second"));
        assertEquals(root.resolve("first/a"), first.resolve(parent.resolve("a").toString()));
        assertEquals(root.resolve("second/a"), second.resolve(parent.resolve("a").toString()));
        assertThrows(IllegalArgumentException.class, () -> new WorktreePathMapping(parent, parent));
        assertThrows(IllegalArgumentException.class, () -> new WorktreePathMapping(Path.of("relative"), parent));
    }
}
