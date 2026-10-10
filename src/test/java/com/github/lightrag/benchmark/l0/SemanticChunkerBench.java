package com.github.lightrag.benchmark.l0;

import com.github.lightrag.benchmark.BenchmarkStats;
import com.github.lightrag.core.SemanticChunker;
import com.github.lightrag.llm.LlmClient;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;

import static org.mockito.ArgumentMatchers.anyString;

/**
 * L0-1: 语义分块基准 - SemanticChunker.chunk
 * 纯 JVM: Mock LlmClient 返回确定性伪向量,隔离 embedding 网络开销,只测分块计算
 * CI 可跑
 */
@Slf4j
public class SemanticChunkerBench {

    private static final SemanticChunker chunker = initChunker();
    private static final int SAMPLES = 20;

    private static SemanticChunker initChunker() {
        LlmClient llm = Mockito.mock(LlmClient.class);
        Mockito.when(llm.embed(anyString())).thenAnswer(inv -> deterministicVec(inv.getArgument(0)));
        return new SemanticChunker(llm);
    }

    /**
     * 基于文本 hash 生成 1024 维确定性向量(同文本同向量,不同文本向量不同)
     */
    private static List<Float> deterministicVec(String text) {
        List<Float> vec = new ArrayList<>(1024);
        int seed = text.hashCode();
        for (int i = 0; i < 1024; i++) {
            seed = seed * 31 + 17;
            vec.add((float) Math.sin(seed) / 2 + 0.5f);
        }
        return vec;
    }

    private static String buildZhDoc(int sentences) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < sentences; i++) {
            sb.append("第").append(i).append("句:分布式系统与知识图谱在向量检索场景下协同工作,提升检索效率。");
        }
        return sb.toString();
    }

    @Test
    void chunk_5KB() {
        String doc = buildZhDoc(150);
        List<Long> samples = new ArrayList<>();
        for (int s = 0; s < SAMPLES; s++) {
            long start = System.nanoTime();
            chunker.chunk(doc, 1200, 0.2);
            samples.add((System.nanoTime() - start) / 1_000_000);
        }
        BenchmarkStats.save("L0-SemanticChunker-5KB", BenchmarkStats.compute(samples));
    }

    @Test
    void chunk_100KB() {
        String doc = buildZhDoc(3000);
        List<Long> samples = new ArrayList<>();
        for (int s = 0; s < SAMPLES; s++) {
            long start = System.nanoTime();
            chunker.chunk(doc, 1200, 0.2);
            samples.add((System.nanoTime() - start) / 1_000_000);
        }
        BenchmarkStats.save("L0-SemanticChunker-100KB", BenchmarkStats.compute(samples));
    }
}
