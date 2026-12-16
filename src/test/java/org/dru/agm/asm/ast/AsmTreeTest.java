package org.dru.agm.asm.ast;

import org.dru.agm.asm.module.*;
import org.dru.agm.asm.x86.*;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.dru.agm.asm.module.AsmBinding.*;
import static org.dru.agm.asm.module.AsmSection.*;
import static org.dru.agm.asm.x86.AsmOperandSize.*;
import static org.junit.jupiter.api.Assertions.*;

class AsmTreeTest {
    private final AsmSymbol entry = new AsmSymbol("entry", GLOBAL, AsmSymbolKind.FUNCTION);
    private final AsmLabelNode label = new AsmLabelNode(new AsmSymbol("loop", LOCAL));
    private final AsmAlignNode align = new AsmAlignNode(16);
    private final AsmBlockNode body = new AsmBlockNode(List.of(label, align));
    private final AsmFunctionNode function = new AsmFunctionNode(entry, body);
    private final AsmDataNode raw = new AsmDataNode(BYTE, new byte[]{(byte) 0x90});
    private final AsmSectionNode text = new AsmSectionNode(TEXT, List.of(raw, function));
    private final AsmReserveNode reserve = new AsmReserveNode(DWORD, 32);
    private final AsmSectionNode bss = new AsmSectionNode(BSS, List.of(reserve));
    private final AsmProgramNode root = new AsmProgramNode(new AsmTarget(AsmMode.BITS32, Set.of()),
            new AsmSymbolTable(List.of(entry, label.symbol()), List.of(new AsmExport(entry))),
            List.of(text, bss));

    @Test
    void traversesInSourceOrderAndCombinesResults() {
        final var seen = new ArrayList<AsmNode>();
        final var visitor = new AsmAbstractVisitor<Integer, List<AsmNode>>() {
            @Override
            protected Integer visitNode(final AsmNode node, final List<AsmNode> context) {
                context.add(node);
                return 1;
            }

            @Override
            protected Integer combine(final Integer previous, final Integer next) {
                return previous + next;
            }
        };
        assertEquals(9, root.accept(visitor, seen));
        assertEquals(List.of(root, text, raw, function, body, label, align, bss, reserve), seen);
    }

    @Test
    void unchangedChildrenKeepIdentity() {
        assertSame(root, root.accept(new AsmRewriterVisitor<Void>(), null));
        assertSame(root, root.withSections(new ArrayList<>(root.sections())));
        assertSame(text, text.withChildren(List.of(raw, function)));
        assertSame(function, function.withBody(body));
        assertSame(body, body.withChildren(List.of(label, align)));
        final var empty = new AsmBlockNode(List.of());
        assertSame(empty, empty.accept(new AsmRewriterVisitor<Void>(), null));
    }

    @Test
    void rewritesOnlyOnePath() {
        final var visitor = new AsmRewriterVisitor<Integer>() {
            @Override
            public AsmNode visitAlignNode(final AsmAlignNode node, final Integer boundary) {
                return node.alignment() == boundary ? node : new AsmAlignNode(boundary);
            }
        };
        final var result = (AsmProgramNode) root.accept(visitor, 8);
        assertNotSame(root, result);
        assertSame(root.symbols(), result.symbols());
        assertSame(root.target(), result.target());
        assertSame(bss, result.sections().get(1));
        final var section = result.sections().getFirst();
        assertNotSame(text, section);
        assertSame(TEXT, section.section());
        assertSame(raw, section.children().getFirst());
        final var fn = assertInstanceOf(AsmFunctionNode.class, section.children().getLast());
        assertNotSame(function, fn);
        assertSame(entry, fn.symbol());
        assertNotSame(body, fn.body());
        assertSame(label, fn.body().children().getFirst());
        assertEquals(8, assertInstanceOf(AsmAlignNode.class, fn.body().children().getLast()).alignment());
        assertEquals(16, align.alignment());
        assertSame(result, result.accept(visitor, 8));
    }

    @Test
    void contentsAndDataAreImmutable() {
        final var source = new ArrayList<AsmNode>(List.of(raw));
        final var block = new AsmBlockNode(source);
        final var section = new AsmSectionNode(DATA, source);
        source.clear();
        assertEquals(List.of(raw), block.children());
        assertEquals(List.of(raw), section.children());
        assertThrows(UnsupportedOperationException.class, () -> block.children().clear());
        assertThrows(UnsupportedOperationException.class, () -> section.children().clear());
        assertThrows(UnsupportedOperationException.class, () -> root.sections().clear());
        final var bytes = new byte[]{1, 2, 3, 4};
        final var data = new AsmDataNode(WORD, bytes);
        bytes[0] = 9;
        data.bytes()[1] = 9;
        assertArrayEquals(new byte[]{1, 2, 3, 4}, data.bytes());
        assertEquals(WORD, data.size());
        assertEquals(DWORD, reserve.size());
        assertEquals(32, reserve.count());
    }

    @Test
    void rejectsMalformedDirectivesAndDefinitions() {
        assertThrows(IllegalArgumentException.class, () -> new AsmDataNode(WORD, new byte[3]));
        assertThrows(IllegalArgumentException.class, () -> new AsmDataNode(BYTE, new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> new AsmReserveNode(BYTE, -1));
        for (final int n : new int[]{Integer.MIN_VALUE, -1, 0, 3})
            assertThrows(IllegalArgumentException.class, () -> new AsmAlignNode(n));
        final var external = new AsmSymbol("external", EXTERN, AsmSymbolKind.FUNCTION);
        assertThrows(IllegalArgumentException.class, () -> new AsmLabelNode(external));
        assertThrows(IllegalArgumentException.class, () -> new AsmFunctionNode(external, body));
        assertThrows(IllegalArgumentException.class, () -> new AsmFunctionNode(label.symbol(), body));
    }

    @Test
    void rejectsInvalidNestingAndReplacements() {
        assertThrows(IllegalArgumentException.class, () -> body.withChildren(List.of(function)));
        assertThrows(IllegalArgumentException.class, () -> text.withChildren(List.of(bss)));
        assertThrows(IllegalArgumentException.class, () -> text.withChildren(List.of(root)));
        final var invalid = new AsmRewriterVisitor<Void>() {
            @Override
            public AsmNode visitBlockNode(final AsmBlockNode node, final Void context) {
                return raw;
            }
        };
        assertThrows(IllegalArgumentException.class, () -> root.accept(invalid, null));
    }
}
