package org.dru.agm.asm.optimization;

import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.module.*;
import org.dru.agm.asm.optimization.AsmCompressedSize.Rules;

import java.util.*;

/** The caller guarantees independent, symbolic access to each named object, including from other objects. */
final class AsmMovableData {
    private record Item(AsmLabelNode label, AsmDataNode data) {}
    private record Variant(String name, int index, List<AsmSectionNode> source, List<AsmSectionNode> replacement) {
        Variant(final String name, final int index, final AsmSectionNode source, final List<AsmSectionNode> replacement) {
            this(name, index, List.of(source), replacement);
        }

        AsmProgramNode apply(final AsmProgramNode program) {
            final int end = index + source.size();
            if (end > program.sections().size() || !program.sections().subList(index, end).equals(source)) return program;
            final var sections = new ArrayList<>(program.sections());
            sections.subList(index, end).clear();
            sections.addAll(index, replacement);
            return program.withSections(sections);
        }

        AsmProgramNode restore(final AsmProgramNode program) {
            final int end = index + replacement.size();
            if (end > program.sections().size() || !program.sections().subList(index, end).equals(replacement))
                return program;
            final var sections = new ArrayList<>(program.sections());
            sections.subList(index, end).clear();
            sections.addAll(index, source);
            return program.withSections(sections);
        }
    }

    private final List<Variant> variants;
    private final Map<Rules, Variant> layouts = new EnumMap<>(Rules.class);
    private final Rules rules;

    AsmMovableData(final AsmProgramNode program, final Set<AsmSymbol> movable) {
        this(program, movable, Rules.ALL);
    }

    AsmMovableData(final AsmProgramNode program, final Set<AsmSymbol> movable, final Rules rules) {
        this.rules = rules;
        final var result = new ArrayList<Variant>();
        if (!movable.isEmpty()) {
            for (int i = 0; i < program.sections().size(); i++) {
                final var source = program.sections().get(i);
                final var items = items(source, movable);
                if (items.isEmpty()) continue;
                final var sized = new ArrayList<>(items);
                sized.sort(Comparator.comparingInt(item -> item.data.bytes().length));
                final var ordered = source.withChildren(nodes(sized));
                if (ordered != source) layouts.put(Rules.DATA, new Variant("data", i, source, List.of(ordered)));
                if (i + 1 < program.sections().size()) {
                    final var next = program.sections().get(i + 1);
                    if (!items(next, movable).isEmpty() && source.section().flags().equals(next.section().flags())
                            && source.section().alignment() == next.section().alignment()) {
                        final var pair = List.of(source, next);
                        layouts.put(Rules.SECTIONS, new Variant("sections", i, pair, List.of(next, source)));
                        layouts.put(Rules.COMBINED, new Variant("combined", i, pair, List.of(next, ordered)));
                    }
                }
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
            if (!(children.get(i) instanceof AsmLabelNode label) || label.position() != null || !movable.contains(label.symbol())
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

    void configure(final List<AsmOptimizer.Pass> passes, final AsmProgramNode program) {
        if (rules == Rules.ALL) addPasses(passes);
        else passes.clear();
        for (final var rule : Rules.values()) {
            if (rule == Rules.ALL || rules != Rules.ALL && rule != rules) continue;
            passes.add(new AsmOptimizer.Pass(rule.name().toLowerCase(Locale.ROOT), p -> apply(p, rule)));
        }
        if (rules == Rules.ALL) passes.addAll(AsmCompressionPasses.passes(program));
    }

    private AsmProgramNode apply(final AsmProgramNode program, final Rules rule) {
        return combine(program, rule == Rules.COMBINED
                ? EnumSet.range(Rules.LIFETIME, Rules.SECTIONS) : EnumSet.of(rule));
    }

    AsmProgramNode combine(final AsmProgramNode program, final Set<Rules> selected) {
        var next = program;
        if (selected.contains(Rules.LIFETIME)) next = AsmCompressionOrder.lifetime(next);
        if (selected.contains(Rules.SCHEDULE)) next = AsmCompressionOrder.schedule(next);
        if (selected.contains(Rules.CODE)) next = AsmCompressionPasses.shortFirst(next);
        final var data = selected.contains(Rules.DATA) ? layouts.get(Rules.DATA) : null;
        final var layout = selected.contains(Rules.SECTIONS)
                ? layouts.getOrDefault(data == null ? Rules.SECTIONS : Rules.COMBINED, data) : data;
        return layout == null ? next : layout.apply(next);
    }

    // Only canonicalize the exact immutable permutations built above. Any other change fails the module check.
    AsmProgramNode canonical(final AsmProgramNode candidate) {
        for (final var variant : layouts.values()) {
            final var restored = variant.restore(candidate);
            if (restored != candidate) return restored;
        }
        for (final var variant : variants) {
            final var restored = variant.restore(candidate);
            if (restored != candidate) return restored;
        }
        return candidate;
    }
}
