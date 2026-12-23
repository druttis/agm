package org.dru.agm.asm;

import com.sun.management.ThreadMXBean;
import org.dru.agm.asm.analysis.*;
import org.dru.agm.asm.optimization.AsmOptimizer;
import org.dru.agm.asm.source.*;
import org.dru.agm.asm.verification.*;
import org.dru.agm.asm.x86.*;

import java.lang.management.ManagementFactory;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.Callable;

/** Reproducible reference inputs. Allocation covers the driving Java thread only. */
public final class AsmBenchmark {
    private static final ThreadMXBean THREADS = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
    private static final AsmTarget TARGET = new AsmTarget(AsmMode.BITS32, Set.of());

    private record Sample(long nanos, long bytes) {}

    private static <T> T measure(final List<Sample> stages, final Callable<T> operation) throws Exception {
        final long before = THREADS.getCurrentThreadAllocatedBytes();
        final long start = System.nanoTime();
        final var value = operation.call();
        final long elapsed = System.nanoTime() - start;
        final long allocated = THREADS.getCurrentThreadAllocatedBytes() - before;
        stages.add(new Sample(elapsed, allocated));
        return value;
    }

    public static void main(final String[] args) throws Exception {
        if (!THREADS.isThreadAllocatedMemoryEnabled()) THREADS.setThreadAllocatedMemoryEnabled(true);
        final var dir = Files.createDirectories(Path.of(args[0]));
        final var names = List.of("read", "analysis", "optimize", "verify");
        final var rows = new ArrayList<String>();
        rows.add("instructions,stage,median_ms,median_allocated_bytes");
        for (final int count : List.of(16, 1024)) {
            final var path = dir.resolve(count + ".asm");
            Files.writeString(path, "bits 32\nsection .text\n" + "mov eax,eax\nadd eax,ecx\n".repeat(count / 2));
            final var samples = new ArrayList<List<Sample>>();
            for (int i = -1; i < 5; i++) {
                final var stages = new ArrayList<Sample>();
                final var program = measure(stages, () -> AsmNasmParser.parse(
                        AsmPreprocessorVisitor.preprocess(AsmSourceFile.read(path)), TARGET).program());
                final var live = measure(stages, () -> AsmLiveness.analyze(AsmControlFlow.build(program)));
                if (live.before().size() != count) throw new IllegalStateException("Unexpected instruction count");
                final var optimized = measure(stages, () -> AsmOptimizer.optimize(program));
                final var proved = measure(stages, () -> AsmSymbolic.equivalent(
                        AsmSequence.from(program), AsmSequence.from(optimized)));
                if (!proved || optimized == program) throw new IllegalStateException("Expected proven change");
                if (i >= 0) samples.add(stages);
            }
            for (int i = 0; i < names.size(); i++) {
                final int index = i;
                final var values = samples.stream().map(run -> run.get(index)).toList();
                final long nanos = values.stream().mapToLong(Sample::nanos).sorted().toArray()[2];
                final long bytes = values.stream().mapToLong(Sample::bytes).sorted().toArray()[2];
                rows.add(String.format(Locale.ROOT, "%d,%s,%.3f,%d", count, names.get(i), nanos / 1e6, bytes));
            }
        }
        Files.write(dir.resolve("java.csv"), rows);
        rows.forEach(System.out::println);
    }
}
