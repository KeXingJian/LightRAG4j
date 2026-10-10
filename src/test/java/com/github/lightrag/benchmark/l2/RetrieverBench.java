package com.github.lightrag.benchmark.l2;

import com.github.lightrag.benchmark.BenchData;
import com.github.lightrag.benchmark.BenchmarkReporter;
import com.github.lightrag.benchmark.BenchmarkStats;
import com.github.lightrag.core.DualLevelRetriever;
import com.github.lightrag.model.RetrieveResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.junit.jupiter.EnabledIf;
import org.springframework.test.context.TestConstructor;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * L2-8: Retriever 基准 - 三模式(local/global/hybrid)检索延迟 + 命中率
 * 需要 Neo4j + Qdrant + LLM API (OPENAI_API_KEY)
 */
@Slf4j
@SpringBootTest
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@RequiredArgsConstructor
@EnabledIf("#{T(com.github.lightrag.benchmark.BenchEnv).neo4jUp() && T(com.github.lightrag.benchmark.BenchEnv).qdrantUp()}")
public class RetrieverBench {

    private final DualLevelRetriever retriever;

    @Test
    void retrieve_hybrid() {
        BenchData.Corpus corpus = BenchData.medium();
        List<BenchData.Query> queries = corpus.queries();
        // 取前 10 条查询测延迟,同时统计命中率
        int limit = Math.min(10, queries.size());
        AtomicInteger hit = new AtomicInteger(0);
        List<Long> samples = new ArrayList<>();

        for (int i = 0; i < limit; i++) {
            BenchData.Query q = queries.get(i);
            long start = System.currentTimeMillis();
            RetrieveResult result = retriever.retrieve(q.query(), q.mode());
            long cost = System.currentTimeMillis() - start;
            samples.add(cost);
            // 命中判定: 期望实体是否出现在检索结果
            boolean hitFlag = result.getEntities().stream()
                    .anyMatch(e -> q.expectedEntities().contains(e.getName()));
            if (hitFlag) hit.incrementAndGet();
            log.info("[kxj: RetrieverBench - {} 耗时{}ms 命中={}]", q.id(), cost, hitFlag);
        }

        BenchmarkStats.save("L2-Retriever-hybrid", BenchmarkStats.compute(samples));
        log.info("[kxj: RetrieverBench - 命中率 {}/{} = {}%]",
                hit.get(), limit, hit.get() * 100.0 / limit);
        BenchmarkReporter.generate();
    }

    @Test
    void retrieve_local_global_hybrid() {
        BenchData.Corpus corpus = BenchData.medium();
        List<BenchData.Query> queries = corpus.queries().subList(0, Math.min(6, corpus.queries().size()));
        String[] modes = {"local", "global", "hybrid"};
        for (String mode : modes) {
            List<Long> samples = new ArrayList<>();
            for (BenchData.Query q : queries) {
                long start = System.currentTimeMillis();
                retriever.retrieve(q.query(), mode);
                samples.add(System.currentTimeMillis() - start);
            }
            BenchmarkStats.save("L2-Retriever-" + mode, BenchmarkStats.compute(samples));
        }
        BenchmarkReporter.generate();
    }
}
