package org.dru.agm.asm.source;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class AsmSourceParserTest {
    private static AsmSourceFile parse(final String text) {
        final var file = AsmSourceFile.parse(Path.of("module.asm"), text);
        assertEquals(text, file.render());
        return file;
    }

    private static List<String> values(final List<AsmSourceToken> tokens) {
        return tokens.stream().map(AsmSourceToken::value).toList();
    }

    @Test
    void declarationsKeepExpressionsAndTrailingComments() {
        final var file = parse("""
                %define N 4
                %IDefine Sum(a,b) ((a)+(b))
                %assign i (N + 1) << 2 ; keep
                %include "not read.inc"
                %undef N
                %define EMPTY
                """);
        final var nodes = file.nodes();
        assertEquals(6, nodes.size());
        final var n = assertInstanceOf(AsmDefineNode.class, nodes.get(0));
        assertEquals("N", n.name());
        assertFalse(n.ignoreCase());
        assertEquals(List.of("4"), values(n.replacement()));
        final var sum = assertInstanceOf(AsmDefineNode.class, nodes.get(1));
        assertEquals("Sum", sum.name());
        assertTrue(sum.ignoreCase());
        assertEquals(List.of("(", "a", ",", "b", ")", "(", "(", "a", ")", "+", "(", "b", ")", ")"),
                values(sum.replacement()));
        final var assign = assertInstanceOf(AsmAssignNode.class, nodes.get(2));
        assertEquals("i", assign.name());
        assertEquals(List.of("(", "N", "+", "1", ")", "<<", "2"), values(assign.expression()));
        assertTrue(assign.line().text().endsWith("; keep\n"));
        assertEquals(List.of("\"not read.inc\""), values(assertInstanceOf(AsmIncludeNode.class, nodes.get(3)).path()));
        assertEquals("N", assertInstanceOf(AsmUndefNode.class, nodes.get(4)).name());
        assertTrue(assertInstanceOf(AsmDefineNode.class, nodes.get(5)).replacement().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> nodes.add(n));
        assertThrows(UnsupportedOperationException.class, () -> n.replacement().clear());
    }

    @Test
    void allBranchesRemainInSourceOrder() {
        final var file = parse("""
                ; lead
                %ifdef DEBUG
                    %if 0
                        %include "missing.inc"
                    %elif N >= 4
                    %else
                        %custom keep
                    %endif
                %elifdef ALTERNATE
                %elif 1
                    %ifndef RELEASE
                        db 42
                    %endif
                %else
                %endif ; end
                ; tail
                """);
        final var conditional = assertInstanceOf(AsmConditionalNode.class, file.nodes().get(1));
        assertEquals(List.of("%ifdef", "%elifdef", "%elif", "%else"),
                conditional.branches().stream().map(AsmConditionalNode.Branch::directive).toList());
        assertTrue(conditional.branches().getLast().body().isEmpty());
        final var inner = assertInstanceOf(AsmConditionalNode.class, conditional.branches().getFirst().body().getFirst());
        assertEquals(3, inner.branches().size());
        assertInstanceOf(AsmIncludeNode.class, inner.branches().getFirst().body().getFirst());
        assertEquals(List.of("N", ">=", "4"), values(inner.branches().get(1).condition()));
        assertInstanceOf(AsmRawLineNode.class, inner.branches().getLast().body().getFirst());
        final var nested = assertInstanceOf(AsmConditionalNode.class, conditional.branches().get(2).body().getFirst());
        assertEquals("%ifndef", nested.branches().getFirst().directive());
        assertEquals(file.text().indexOf("%ifdef"), conditional.span().start());
        assertEquals(file.text().indexOf("; tail"), conditional.span().end());
        final var visited = new ArrayList<Integer>();
        file.accept((line, rows) -> rows.add(line.span().line()), visited);
        assertEquals(java.util.stream.IntStream.rangeClosed(1, 16).boxed().toList(), visited);
    }

    @Test
    void nestedMacroRepeatAndCallsKeepGroupedArguments() {
        final var file = parse("""
                emit 1, 2
                %macro emit 2-3 0
                    %rep %1 + 1
                        %%local: db %2
                        %if %0 > 2
                            trace %3
                        %endif
                    %endrep
                %endmacro
                %imacro TRACE 1
                    %rep 1
                        %rep 2
                            db %1
                        %endrep
                    %endrep
                %endmacro
                start: emit {1, 2}, "a,b", f(x,y) ; end
                EMIT 1, 2
                """);
        assertInstanceOf(AsmMacroCallNode.class, file.nodes().getFirst());
        final var macro = assertInstanceOf(AsmMacroNode.class, file.nodes().get(1));
        assertEquals("emit", macro.name());
        assertEquals(List.of("2", "-", "3", "0"), values(macro.parameters()));
        final var repeat = assertInstanceOf(AsmRepeatNode.class, macro.body().getFirst());
        assertEquals(List.of("%1", "+", "1"), values(repeat.count()));
        final var conditional = assertInstanceOf(AsmConditionalNode.class, repeat.body().get(1));
        final var trace = assertInstanceOf(AsmMacroCallNode.class, conditional.branches().getFirst().body().getFirst());
        assertEquals("trace", trace.name());
        final var insensitive = assertInstanceOf(AsmMacroNode.class, file.nodes().get(2));
        assertTrue(insensitive.ignoreCase());
        final var outer = assertInstanceOf(AsmRepeatNode.class, insensitive.body().getFirst());
        assertInstanceOf(AsmRepeatNode.class, outer.body().getFirst());
        final var call = assertInstanceOf(AsmMacroCallNode.class, file.nodes().get(3));
        assertEquals("emit", call.name());
        assertEquals(3, call.arguments().size());
        assertEquals(List.of("{", "1", ",", "2", "}"), values(call.arguments().getFirst()));
        assertEquals(List.of("\"a,b\""), values(call.arguments().get(1)));
        assertEquals(List.of("f", "(", "x", ",", "y", ")"), values(call.arguments().getLast()));
        assertInstanceOf(AsmRawLineNode.class, file.nodes().getLast());
        assertThrows(UnsupportedOperationException.class, () -> call.arguments().getFirst().clear());
        assertThrows(UnsupportedOperationException.class, () -> macro.body().clear());
    }

    @Test
    void visitorCanSelectDirectivesInsideBlocks() {
        final var file = parse("%macro A 0\n%rep 3\n%define KEY 2\n%endrep\n%endmacro\nA\n");
        final var names = new ArrayList<String>();
        final var visitor = new AsmSourceVisitor<List<String>>() {
            @Override
            public void visitLine(final AsmSourceLine line, final List<String> context) {}

            @Override
            public void visitDefineNode(final AsmDefineNode node, final List<String> context) {
                context.add(node.name());
            }

            @Override
            public void visitMacroCallNode(final AsmMacroCallNode node, final List<String> context) {
                assertTrue(node.arguments().isEmpty());
                context.add(node.name());
            }
        };
        file.accept(visitor, names);
        assertEquals(List.of("KEY", "A"), names);
    }
}
