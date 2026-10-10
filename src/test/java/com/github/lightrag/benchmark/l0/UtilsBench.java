package com.github.lightrag.benchmark.l0;

import com.github.lightrag.benchmark.BenchmarkStats;
import com.github.lightrag.utils.LightRAGUtils;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * L0-4: 基础工具基准 - cosineSimilarity / containsChinese
 * 纯 JVM,无外部依赖,CI 可跑
 */
@Slf4j
public class UtilsBench {

    private static final int SAMPLES = 30;
    private static final int DIM = 1024;

    @Test
    void cosineSimilarity_1024d() {
        Random rand = new Random(42L);
        List<List<Float>> vecs = new ArrayList<>();
        for (int i = 0; i < 1000; i++) {
            List<Float> v = new ArrayList<>(DIM);
            for (int d = 0; d < DIM; d++) v.add(rand.nextFloat());
            vecs.add(v);
        }
        List<Long> samples = new ArrayList<>();
        for (int s = 0; s < SAMPLES; s++) {
            long start = System.nanoTime();
            for (int i = 0; i < 100; i++) {
                LightRAGUtils.cosineSimilarity(vecs.get(i), vecs.get(i + 1));
            }
            samples.add((System.nanoTime() - start) / 1_000_000);
        }
        BenchmarkStats.save("L0-Utils-cosineSimilarity", BenchmarkStats.compute(samples));
    }

    @Test
    void containsChinese() {
        String zh = "中文语料包含大量汉字,用于基准测试。";
        String en = "This is an English benchmark corpus without CJK characters.";
        List<Long> samples = new ArrayList<>();
        for (int s = 0; s < SAMPLES; s++) {
            long start = System.nanoTime();
            for (int i = 0; i < 1000; i++) {
                LightRAGUtils.containsChinese(i % 2 == 0 ? zh : en);
            }
            samples.add((System.nanoTime() - start) / 1_000_000);
        }
        BenchmarkStats.save("L0-Utils-containsChinese", BenchmarkStats.compute(samples));
    }
}
