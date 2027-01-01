package com.example.platform.timeline.api.revision;

import java.util.ArrayDeque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/** Parent edges only. The caller binds the parent lookup to one authorized history. */
public record RevisionGraph<R>(Function<R, List<R>> parents) {
    public boolean isAncestor(R ancestor, R descendant) {
        return walk(descendant, ancestor).contains(ancestor);
    }

    private Set<R> walk(R start, R stop) {
        var visited = new LinkedHashSet<R>();
        var pending = new ArrayDeque<R>();
        pending.add(start);
        while (!pending.isEmpty()) {
            R next = pending.removeLast();
            if (!visited.add(next)) continue;
            if (next.equals(stop)) break;
            pending.addAll(parents.apply(next));
        }
        return visited;
    }

    /** An ancestor of a common node is common too, so removing direct parents suffices. */
    public Set<R> bestBases(R left, R right) {
        var common = walk(left, null);
        common.retainAll(walk(right, null));
        var maximal = new LinkedHashSet<>(common);
        for (R node : common) maximal.removeAll(parents.apply(node));
        return Set.copyOf(maximal);
    }
}
