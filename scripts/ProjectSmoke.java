import java.nio.file.Path;
import org.dru.agm.asm.source.AsmProjectOptimizer;

public final class ProjectSmoke {
    public static void main(final String[] args) throws Exception {
        final var report = AsmProjectOptimizer.preview(Path.of("result-project/demo.agm"));
        if (report.modules().size() != 2 || report.before() != 12 || report.after() != 12
                || !Path.of("helper.asm").equals(report.providers().get("helper")))
            throw new AssertionError(report.summary());
        System.out.println(report.summary());
    }
}
