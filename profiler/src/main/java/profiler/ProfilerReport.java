package profiler;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

public final class ProfilerReport {

    private ProfilerReport() {}

    public static void print(int topN, String sortBy, String csvPath) {
        Map<String, long[]> raw = Profiler.snapshot();
        if (raw.isEmpty()) {
            System.out.println("[Profiler] No data collected.");
            return;
        }

        List<MethodStats> all = raw.entrySet().stream()
                .map(e -> new MethodStats(e.getKey(), e.getValue()[0], e.getValue()[1], e.getValue()[2]))
                .toList();

        Comparator<MethodStats> comparator = comparatorFor(sortBy);
        List<MethodStats> sorted = all.stream()
                .sorted(comparator)
                .toList();

        String label = sortLabel(sortBy);
        List<MethodStats> topEntries = sorted.stream().limit(topN).toList();

        printTable(topEntries, topN, label);

        if (csvPath != null && !csvPath.isBlank()) {
            writeCsv(sorted, csvPath);
        }
    }

    private static void printTable(List<MethodStats> entries, int topN, String label) {
        int methodWidth = Math.max("Method".length(),
                entries.stream().mapToInt(e -> e.name().length()).max().orElse(0));

        String headerFmt = "%-" + methodWidth + "s | %7s | %11s | %9s | %9s | %12s%n";
        String rowFmt    = "%-" + methodWidth + "s | %7d | %11.2f | %9.2f | %9.2f | %12.2f%n";

        System.out.println();
        System.out.printf("=== Profiler Report (top %d, sorted by: %s) ===%n", topN, label);
        System.out.printf(headerFmt, "Method", "Calls", "Total ms", "Avg ms", "Self ms", "Avg Self ms");
        System.out.print("-".repeat(methodWidth) + "-+-" + "-".repeat(7) + "-+-"
                + "-".repeat(11) + "-+-" + "-".repeat(9) + "-+-"
                + "-".repeat(9) + "-+-" + "-".repeat(12));
        System.out.println();

        for (MethodStats m : entries) {
            System.out.printf(rowFmt, m.name(), m.calls(),
                    m.totalInclusiveMs(), m.avgInclusiveMs(),
                    m.totalSelfMs(), m.avgSelfMs());
        }
        System.out.println();
    }

    private static void writeCsv(List<MethodStats> all, String csvPath) {
        try (PrintWriter pw = new PrintWriter(
                Files.newBufferedWriter(Path.of(csvPath), StandardCharsets.UTF_8))) {
            pw.println("method,calls,total_ms,avg_ms,self_ms,avg_self_ms");
            for (MethodStats m : all) {
                pw.printf("%s,%d,%.2f,%.2f,%.2f,%.2f%n",
                        m.name(), m.calls(),
                        m.totalInclusiveMs(), m.avgInclusiveMs(),
                        m.totalSelfMs(), m.avgSelfMs());
            }
            System.out.println("[Profiler] CSV written to: " + csvPath);
        } catch (IOException e) {
            System.err.println("[Profiler] Failed to write CSV: " + e.getMessage());
        }
    }

    private static Comparator<MethodStats> comparatorFor(String sortBy) {
        return switch (sortBy) {
            case "self" -> Comparator.comparingDouble(MethodStats::totalSelfMs).reversed();
            case "avg"  -> Comparator.comparingDouble(MethodStats::avgInclusiveMs).reversed();
            default     -> Comparator.comparingDouble(MethodStats::totalInclusiveMs).reversed();
        };
    }

    private static String sortLabel(String sortBy) {
        return switch (sortBy) {
            case "self" -> "total self time";
            case "avg"  -> "average inclusive time";
            default     -> "total inclusive time";
        };
    }
}
