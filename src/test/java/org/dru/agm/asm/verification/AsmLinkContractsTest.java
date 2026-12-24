package org.dru.agm.asm.verification;

import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.operand.AsmImmediate;
import org.dru.agm.asm.source.*;
import org.dru.agm.asm.x86.*;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.*;

import static org.dru.agm.asm.instruction.AsmOpcode.MOV;
import static org.dru.agm.asm.verification.AsmVerification.Verdict.*;
import static org.dru.agm.asm.x86.AsmRegister.EAX;
import static org.junit.jupiter.api.Assertions.*;

class AsmLinkContractsTest {
    private static final AsmTarget TARGET = new AsmTarget(AsmMode.BITS32, Set.of());
    private static final AsmFlow.Limits LIMITS = new AsmFlow.Limits(32, 8);

    private static AsmProgramNode parse(final String text) {
        return AsmNasmParser.parse(AsmPreprocessorVisitor.preprocess(
                AsmSourceFile.parse(Path.of("module.asm"), text)), TARGET).program();
    }

    @Test
    void checksEveryGlobalAndReplaysSecondEntry() {
        final var prefix = "global first, second\nfirst: ret\nsecond: ";
        final var p = parse(prefix + "mov eax,eax\nret\n");
        assertEquals(PROVED, AsmVerification.check(p, parse(prefix + "ret\n"), LIMITS).verdict());
        final var report = AsmVerification.check(p, parse(prefix + "mov eax,1\nret\n"), LIMITS);
        assertEquals(COUNTEREXAMPLE, report.verdict(), report::summary);
        assertTrue(report.reason().contains("entry=second"));
        assertTrue(report.counterexample().isPresent());
        assertEquals(INCONCLUSIVE, AsmVerification.check(p, parse("global first\nfirst: ret\n"), LIMITS).verdict());
    }

    @Test
    void directCallNeedsCompleteEffect() {
        final var p = parse("extern helper\ncall helper\nret\n");
        final var q = parse("mov eax,7\nret\n");
        final var effect = new AsmSequence(TARGET, List.of(new AsmInstructionNode(MOV, EAX, new AsmImmediate(7))));
        final var contract = new AsmLinkContracts(Map.of(), Map.of(p.symbols().symbols().get("helper"), effect));
        assertEquals(INCONCLUSIVE, AsmVerification.check(p, q, LIMITS).verdict());
        final var report = AsmVerification.check(p, q, LIMITS, contract);
        assertEquals(PROVED, report.verdict(), report::summary);
        assertEquals(COUNTEREXAMPLE, AsmVerification.check(p, parse("ret\n"), LIMITS, contract).verdict());
    }

    @Test
    void relocationsShareMemoryAndWrapAt32Bits() {
        final var p = parse("extern buffer\nmov eax,buffer+4\nmov ecx,[buffer+eax*2+4]\nret\n");
        final var q = parse("mov eax,0\nmov ecx,[eax*2]\nret\n");
        final var contract = new AsmLinkContracts(Map.of(p.symbols().symbols().get("buffer"), 0xffff_fffcL), Map.of());
        assertEquals(INCONCLUSIVE, AsmVerification.check(p, q, LIMITS).verdict());
        final var report = AsmVerification.check(p, q, LIMITS, contract);
        assertEquals(PROVED, report.verdict(), report::summary);
    }

    @Test
    void symbolicBasesCoverAllPlacementsAndRejectLiveRegisters() {
        final var p = parse("extern buffer\nmov eax,buffer+4\nret\n");
        final var q = parse("extern buffer\nlea eax,[buffer+4]\nret\n");
        final var symbol = p.symbols().symbols().get("buffer");
        final var contract = new AsmLinkContracts(Map.of(), Map.of(), Map.of(symbol, AsmRegister.EDI));
        final var report = AsmVerification.check(p, q, LIMITS, contract);
        assertEquals(PROVED, report.verdict(), report::summary);
        final var live = parse("extern buffer\nmov di,0\nlea eax,[buffer+4]\nret\n");
        assertEquals(INCONCLUSIVE, AsmVerification.check(p, live, LIMITS, contract).verdict());
    }

    @Test
    void byteAliasChangesTheValueRead() {
        final var prefix = "extern one,two\nmov dword [one],0\n";
        final var p = parse(prefix + "mov byte [two],1\nmov eax,[one]\nret\n");
        final var q = parse(prefix + "mov byte [two],1\nmov eax,[one]\nmov eax,0\nret\n");
        final var symbols = p.symbols().symbols();
        final var symbolic = new AsmLinkContracts(Map.of(), Map.of(),
                Map.of(symbols.get("one"), AsmRegister.ESI, symbols.get("two"), AsmRegister.EDI));
        final var witness = AsmVerification.check(p, q, LIMITS, symbolic);
        assertEquals(COUNTEREXAMPLE, witness.verdict(), witness::summary);
        final var inputs = witness.counterexample().orElseThrow().registers();
        assertTrue(((inputs.get(AsmRegister.EDI.index()) - inputs.get(AsmRegister.ESI.index())) & 0xffff_ffffL) < 4);
        for (final long offset : List.of(0L, 3L, 4L)) {
            final var contract = new AsmLinkContracts(Map.of(symbols.get("one"), 100L,
                    symbols.get("two"), 100L + offset), Map.of());
            final var report = AsmVerification.check(p, q, LIMITS, contract);
            assertEquals(offset == 4 ? PROVED : COUNTEREXAMPLE, report.verdict(), report::summary);
        }
    }
}
