package org.dru.agm.asm.optimization;

import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.module.*;

import java.util.*;

/** The caller guarantees independent, symbolic access to each named object, including from other objects. */
final class AsmMovableData {
    private record Item(AsmLabelNode label, AsmDataNode data) {}
    private record Variant(String name, int index, AsmSectionNode source, List<AsmSectionNode> replacement) {
        AsmProgramNode apply(final AsmProgramNode program) {
            if (program.sections().get(index) != source) return program;
            final var sections = new ArrayList<>(program.sections());
            sections.remove(index);
            sections.addAll(index, replacement);
            return program.withSections(sections);
        }

        AsmProgramNode restore(final AsmProgramNode program) {
            final int end = index + replacement.size();
            if (end > program.sections().size() || !program.sections().subList(index, end).equals(replacement))
                return program;
            final var sections = new ArrayList<>(program.sections());
            sections.subList(index, end).clear();
            sections.add(index, source);
            return program.withSections(sections);
        }
    }

    private final List<Variant> variants;

    AsmMovableData(final AsmProgramNode program, final Set<AsmSymbol> movable) {
        final var result = new ArrayList<Variant>();
        if (!movable.isEmpty()) {
            for (int i = 0; i < program.sections().size(); i++) {
                final var source = program.sections().get(i);
                final var items = items(source, movable);
                if (items.isEmpty()) continue;
                items.sort((a, b) -> Arrays.compareUnsigned(a.data.bytes(), b.data.bytes()));
                result.add(new Variant("group-data", i, source, List.of(source.withChildren(nodes(items)))));
                result.add(new Variant("reverse-data", i, source, List.of(source.withChildren(nodes(items.reversed())))));
                if (items.size() > 2) {
                    // For little-endian arrays, similar high bytes often occur at the end.
                    final var suffixes = new ArrayList<>(items);
                    final var keys = new IdentityHashMap<Item, byte[]>();
                    for (final var item : items) {
                        final var bytes = item.data.bytes();
                        for (int l = 0, r = bytes.length - 1; l < r; l++, r--) {
                            final byte tmp = bytes[l];
                            bytes[l] = bytes[r];
                            bytes[r] = tmp;
                        }
                        keys.put(item, bytes);
                    }
                    suffixes.sort((a, b) -> Arrays.compareUnsigned(keys.get(a), keys.get(b)));
                    result.add(new Variant("suffix-data", i, source, List.of(source.withChildren(nodes(suffixes)))));
                }
                if (program.sections().stream().noneMatch(s -> s.section().name().equalsIgnoreCase(".agmD"))) {
                    final var split = new AsmSection(".agmD", source.section().flags(), source.section().alignment());
                    final int mid = items.size() / 2;
                    result.add(new Variant("split-data", i, source, List.of(
                            source.withChildren(nodes(items.subList(0, mid))),
                            new AsmSectionNode(split, nodes(items.subList(mid, items.size()))))));
                }
                break;
            }
        }
        variants = List.copyOf(result);
    }

    private static List<Item> items(final AsmSectionNode source, final Set<AsmSymbol> movable) {
        final var section = source.section();
        final var children = source.children();
        if (section.flags().contains(AsmSectionFlag.EXECUTE) || section.alignment() == 0
                || children.size() < 4 || children.size() % 2 != 0) return List.of();
        final var items = new ArrayList<Item>();
        for (int i = 0; i < children.size(); i += 2) {
            if (!(children.get(i) instanceof AsmLabelNode label) || !movable.contains(label.symbol())
                    || !(children.get(i + 1) instanceof AsmDataNode data) || !data.references().isEmpty()
                    || data.bytes().length % section.alignment() != 0) return List.of();
            items.add(new Item(label, data));
        }
        return items;
    }

    private static List<AsmNode> nodes(final List<Item> items) {
        final var children = new ArrayList<AsmNode>();
        for (final var item : items) {
            children.add(item.label);
            children.add(item.data);
        }
        return children;
    }

    void addPasses(final List<AsmOptimizer.Pass> passes) {
        for (final var variant : variants) passes.add(new AsmOptimizer.Pass(variant.name, variant::apply));
    }

    // Only canonicalize the exact immutable permutations built above. Any other change fails the module check.
    AsmProgramNode canonical(final AsmProgramNode candidate) {
        for (final var variant : variants) {
            final var restored = variant.restore(candidate);
            if (restored != candidate) return restored;
        }
        return candidate;
    }
}
