package profiler;

record MethodStats(
        String name,
        long calls,
        long totalInclusiveNs,
        long totalSelfNs
) {
    double totalInclusiveMs() { return totalInclusiveNs / 1_000_000.0; }
    double avgInclusiveMs()   { return calls == 0 ? 0 : totalInclusiveMs() / calls; }
    double totalSelfMs()      { return totalSelfNs / 1_000_000.0; }
    double avgSelfMs()        { return calls == 0 ? 0 : totalSelfMs() / calls; }
}
