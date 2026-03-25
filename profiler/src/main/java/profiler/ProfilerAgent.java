package profiler;

import java.lang.instrument.Instrumentation;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class ProfilerAgent {

    private ProfilerAgent() {}

    public static void premain(String agentArgs, Instrumentation inst) {
        Map<String, String> args = parseArgs(agentArgs);

        String packagesRaw = args.getOrDefault("packages", "");
        int topN = Integer.parseInt(args.getOrDefault("topN", "20"));
        String sortBy = args.getOrDefault("sortBy", "total");
        String csv = args.getOrDefault("csv", "");

        List<String> packagePrefixes = packagesRaw.isEmpty()
                ? List.of()
                : Arrays.asList(packagesRaw.split(";"));

        System.err.println("[Profiler] Attached. Packages: " + packagesRaw);

        ProfilerTransformer transformer = new ProfilerTransformer(packagePrefixes);
        inst.addTransformer(transformer);

        Runtime.getRuntime().addShutdownHook(new Thread(
                () -> ProfilerReport.print(topN, sortBy, csv)));
    }

    private static Map<String, String> parseArgs(String agentArgs) {
        Map<String, String> map = new HashMap<>();
        if (agentArgs == null || agentArgs.isBlank()) {
            return map;
        }
        for (String pair : agentArgs.split(",")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                map.put(pair.substring(0, eq).strip(), pair.substring(eq + 1).strip());
            }
        }
        return map;
    }
}
