package com.docpilot.ai.evals;

import com.docpilot.ai.AiUsage;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/** Collects check results and writes {@code report.md} and {@code report.json}. */
final class EvalReport {

    record Check(String caseId, String name, boolean passed, String detail) {
    }

    private final String mode;
    private final List<Check> checks = new ArrayList<>();
    private final Map<String, AiUsage> usageByCase = new LinkedHashMap<>();
    private final TreeSet<String> promptVersions = new TreeSet<>();

    EvalReport(String mode) {
        this.mode = mode;
    }

    void check(String caseId, String name, boolean passed, String detail) {
        checks.add(new Check(caseId, name, passed, detail));
    }

    void usage(String caseId, AiUsage usage) {
        usageByCase.merge(caseId, usage, AiUsage::plus);
        if (usage.promptVersion() != null) {
            promptVersions.addAll(List.of(usage.promptVersion().split("\\+")));
        }
    }

    List<Check> failures() {
        return checks.stream().filter(c -> !c.passed()).toList();
    }

    double passRate() {
        return checks.isEmpty() ? 0 : (double) checks.stream().filter(Check::passed).count() / checks.size();
    }

    void write(Path dir, tools.jackson.databind.ObjectMapper mapper) throws Exception {
        Files.createDirectories(dir);
        AiUsage total = AiUsage.sum(new ArrayList<>(usageByCase.values()));
        StringBuilder md = new StringBuilder("# DocPilot AI evaluation\n\n");
        md.append("- Run: ").append(Instant.now()).append(" (").append(mode).append(")\n");
        md.append("- Model: ").append(total.model()).append('\n');
        md.append("- Prompt versions: ").append(String.join(", ", promptVersions)).append('\n');
        md.append(String.format("- Checks: %d, passed: %d (%.1f %%)%n", checks.size(),
                checks.size() - failures().size(), passRate() * 100));
        md.append(String.format("- Tokens: %d in / %d out, model time %d ms, cost %s%n%n", total.tokensIn(),
                total.tokensOut(), total.latencyMs(), total.costUsd() == null ? "n/a (no price)" : "$" + total.costUsd()));
        md.append("| Case | Check | Result | Detail |\n|---|---|---|---|\n");
        for (Check c : checks) {
            md.append("| ").append(c.caseId()).append(" | ").append(c.name()).append(" | ")
                    .append(c.passed() ? "pass" : "**FAIL**").append(" | ")
                    .append(c.detail().replace("|", "\\|").replace("\n", " ")).append(" |\n");
        }
        md.append("\n## Usage per case\n\n| Case | Tokens in | Tokens out | Model time (ms) |\n|---|---|---|---|\n");
        usageByCase.forEach((id, u) -> md.append("| ").append(id).append(" | ").append(u.tokensIn()).append(" | ")
                .append(u.tokensOut()).append(" | ").append(u.latencyMs()).append(" |\n"));
        Files.writeString(dir.resolve("report.md"), md.toString(), StandardCharsets.UTF_8);

        Map<String, Object> json = new LinkedHashMap<>();
        json.put("mode", mode);
        json.put("model", total.model());
        json.put("promptVersions", promptVersions);
        json.put("passRate", passRate());
        json.put("tokensIn", total.tokensIn());
        json.put("tokensOut", total.tokensOut());
        json.put("costUsd", total.costUsd() == null ? null : total.costUsd().toPlainString());
        json.put("checks", checks);
        Files.writeString(dir.resolve("report.json"),
                mapper.writerWithDefaultPrettyPrinter().writeValueAsString(json), StandardCharsets.UTF_8);
    }
}
