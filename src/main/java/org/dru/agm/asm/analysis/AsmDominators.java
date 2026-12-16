package org.dru.agm.asm.analysis;

import java.util.*;

/** Instruction-level dominance with a virtual root for independent entries. */
public record AsmDominators(Map<Integer, Integer> immediate, List<Loop> loops) {
    public static final int ROOT = -1;
    public record Loop(int header, Set<Integer> latches, Set<Integer> body, Set<Integer> exits) {}

    public boolean dominates(final int candidate, final int instruction) {
        if (candidate == ROOT || !immediate.containsKey(instruction))
            return false;
        for (int i = instruction; i != ROOT; i = immediate.get(i))
            if (i == candidate)
                return true;
        return false;
    }

    public static AsmDominators analyze(final AsmControlFlow graph) {
        final var entries = AsmForward.entries(graph);
        final var order = reversePostorder(graph, entries);
        final var predecessors = new ArrayList<List<Integer>>();
        final var rank = new int[graph.sites().size()];
        for (int i = 0; i < rank.length; i++)
            predecessors.add(new ArrayList<>());
        for (int i = 0; i < order.size(); i++) {
            final int site = order.get(i);
            rank[site] = i + 1;
            for (final int next : graph.sites().get(site).successors())
                predecessors.get(next).add(site);
        }
        final var parents = new HashMap<Integer, Integer>();
        entries.forEach(i -> parents.put(i, ROOT));
        boolean changed;
        do {
            changed = false;
            for (final int site : order) {
                if (entries.contains(site))
                    continue;
                Integer parent = null;
                for (final int pred : predecessors.get(site))
                    if (parents.containsKey(pred))
                        parent = parent == null ? pred : intersect(parent, pred, rank, parents);
                if (parent != null && !parent.equals(parents.put(site, parent)))
                    changed = true;
            }
        } while (changed);
        final var tree = new AsmDominators(Map.copyOf(parents), List.of());
        final var backEdges = new TreeMap<Integer, Set<Integer>>();
        for (final int site : order)
            for (final int next : graph.sites().get(site).successors())
                if (rank[next] <= rank[site] && tree.dominates(next, site))
                    backEdges.computeIfAbsent(next, ignored -> new HashSet<>()).add(site);
        final var loops = new ArrayList<Loop>();
        backEdges.forEach((header, latches) -> {
            final var body = new HashSet<Integer>();
            body.add(header);
            final var pending = new ArrayDeque<>(latches);
            while (!pending.isEmpty()) {
                final int i = pending.remove();
                if (body.add(i))
                    pending.addAll(predecessors.get(i));
            }
            final var exits = new HashSet<Integer>();
            for (final int i : body)
                exits.addAll(graph.sites().get(i).successors());
            exits.removeAll(body);
            loops.add(new Loop(header, Set.copyOf(latches), Set.copyOf(body), Set.copyOf(exits)));
        });
        return new AsmDominators(tree.immediate, List.copyOf(loops));
    }

    private static int intersect(final int a, final int b, final int[] rank, final Map<Integer, Integer> parents) {
        int left = a;
        int right = b;
        while (left != right && left != ROOT && right != ROOT) {
            if (rank[left] > rank[right])
                left = parents.get(left);
            else
                right = parents.get(right);
        }
        return left == right ? left : ROOT;
    }

    private static List<Integer> reversePostorder(final AsmControlFlow graph, final Set<Integer> entries) {
        final var seen = new BitSet();
        final var order = new ArrayList<Integer>();
        final var stack = new ArrayDeque<Integer>(entries);
        while (!stack.isEmpty()) {
            final int i = stack.pop();
            if (i < 0) {
                order.add(~i);
            } else if (!seen.get(i)) {
                seen.set(i);
                // The complemented index is an exit marker, avoiding recursion on long functions.
                stack.push(~i);
                for (final int next : graph.sites().get(i).successors())
                    stack.push(next);
            }
        }
        Collections.reverse(order);
        return order;
    }
}
