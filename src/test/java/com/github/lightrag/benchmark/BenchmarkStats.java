package com.github.lightrag.benchmark;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * 基准统计工具: 采样 → mean/p50/p95/p99 → JSON 落盘 (target/bench)
 * 对齐设计文档 §6.2
 */
@Slf4j
public final class BenchmarkStats {

    private static final Path BENCH_DIR = Path.of("target", "bench");
    private static final ObjectMapper MAPPER = new ObjectMapper();

    public record Stats(int count, double meanMs, double p50Ms, double p95Ms, double p99Ms) {
    }

    private BenchmarkStats() {
    }

    public static Stats compute(List<Long> samplesMs) {
        if (samplesMs == null || samplesMs.isEmpty()) {
            return new Stats(0, 0, 0, 0, 0);
        }
        List<Long> sorted = samplesMs.stream().sorted().toList();
        double mean = sorted.stream().mapToLong(Long::longValue).average().orElse(0);
        return new Stats(sorted.size(), mean,
                percentile(sorted, 50), percentile(sorted, 95), percentile(sorted, 99));
    }

    private static double percentile(List<Long> sorted, double p) {
        int idx = (int) Math.ceil(p / 100.0 * sorted.size()) - 1;
        idx = Math.max(0, Math.min(sorted.size() - 1, idx));
        return sorted.get(idx);
    }

    /**
     * 保存单轮基准结果到 target/bench/{name}.json
     * 输出: {"name": ..., "count": ..., "meanMs": ..., "p50Ms": ..., "p95Ms": ..., "p99Ms": ...}
     */
    public static void save(String name, Stats stats) {
        try {
            Files.createDirectories(BENCH_DIR);
            var node = MAPPER.createObjectNode();
            node.put("name", name);
            node.put("count", stats.count());
            node.put("meanMs", stats.meanMs());
            node.put("p50Ms", stats.p50Ms());
            node.put("p95Ms", stats.p95Ms());
            node.put("p99Ms", stats.p99Ms());
            Files.writeString(BENCH_DIR.resolve(name + ".json"), node.toPrettyString());
            log.info("[kxj: 基准结果已保存 {} - {}]", name, node.toPrettyString());
        } catch (Exception e) {
            log.warn("[kxj: 保存基准结果失败 {}]", name, e);
        }
    }

    public static Path benchDir() {
        return BENCH_DIR;
    }
}
