package com.github.lightrag.benchmark;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * 汇总 target/bench/*.json → target/bench/report.md(含 mermaid 图)
 * 对齐设计文档 §7 报告模板
 */
@Slf4j
public final class BenchmarkReporter {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private BenchmarkReporter() {
    }

    public static void generate() {
        Path dir = BenchmarkStats.benchDir();
        if (!Files.exists(dir)) {
            log.warn("[kxj: 无基准结果目录 {}]", dir.toAbsolutePath());
            return;
        }

        List<ObjectNode> results = new ArrayList<>();
        try (Stream<Path> paths = Files.list(dir)) {
            paths.filter(p -> p.getFileName().toString().endsWith(".json"))
                    .sorted()
                    .forEach(p -> {
                        try {
                            results.add((ObjectNode) MAPPER.readTree(p.toFile()));
                        } catch (IOException e) {
                            log.warn("[kxj: 读取基准结果失败 {}]", p, e);
                        }
                    });
        } catch (IOException e) {
            log.error("[kxj: 遍历基准目录失败]", e);
            return;
        }

        String report = buildMarkdown(results);
        Path out = dir.resolve("report.md");
        try {
            Files.writeString(out, report);
            log.info("[kxj: 基准报告已生成 - {}]\n{}", out.toAbsolutePath(), report);
        } catch (IOException e) {
            log.error("[kxj: 写基准报告失败]", e);
        }
    }

    private static String buildMarkdown(List<ObjectNode> results) {
        StringBuilder sb = new StringBuilder();
        sb.append("# LightRAG4j 基准测试报告\n\n");

        // 性能表格
        sb.append("## 1. 各基准结果\n\n");
        sb.append("| 基准 | 采样数 | mean(ms) | p50(ms) | p95(ms) | p99(ms) |\n");
        sb.append("|---|---|---|---|---|---|\n");
        for (ObjectNode r : results) {
            String name = r.path("name").asString(r.path("bench").asString("?"));
            sb.append("| ").append(name)
                    .append(" | ").append(r.path("count").asInt(0))
                    .append(" | ").append(String.format("%.1f", r.path("meanMs").asDouble(0)))
                    .append(" | ").append(String.format("%.1f", r.path("p50Ms").asDouble(0)))
                    .append(" | ").append(String.format("%.1f", r.path("p95Ms").asDouble(0)))
                    .append(" | ").append(String.format("%.1f", r.path("p99Ms").asDouble(0)))
                    .append(" |\n");
        }

        // mermaid bar 图
        sb.append("\n## 2. p50 延迟对比 (mermaid)\n\n");
        sb.append("```mermaid\n");
        sb.append("xychart-beta\n");
        sb.append("    title \"各基准 p50 延迟 (ms)\"\n");
        sb.append("    x-axis [");
        for (int i = 0; i < results.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append("\"").append(results.get(i).path("name").asString("?")).append("\"");
        }
        sb.append("]\n");
        sb.append("    y-axis \"ms\" 0 --> ").append(maxValue(results, "p50Ms")).append("\n");
        sb.append("    bar [");
        for (int i = 0; i < results.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append((int) results.get(i).path("p50Ms").asDouble(0));
        }
        sb.append("]\n");
        sb.append("```\n");

        // 原始 JSON 片段
        sb.append("\n## 3. 原始数据\n\n");
        sb.append("```json\n");
        ArrayNode arr = MAPPER.createArrayNode();
        results.forEach(arr::add);
        sb.append(arr.toPrettyString());
        sb.append("\n```\n");

        return sb.toString();
    }

    private static int maxValue(List<ObjectNode> results, String field) {
        int max = 100;
        for (ObjectNode r : results) {
            max = Math.max(max, (int) Math.ceil(r.path(field).asDouble(0) * 1.2));
        }
        return max;
    }
}
