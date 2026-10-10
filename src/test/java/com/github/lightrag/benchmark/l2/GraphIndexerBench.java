package com.github.lightrag.benchmark.l2;

import com.github.lightrag.benchmark.BenchData;
import com.github.lightrag.benchmark.BenchmarkReporter;
import com.github.lightrag.benchmark.BenchmarkStats;
import com.github.lightrag.core.GraphIndexer;
import com.github.lightrag.model.Chunk;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.junit.jupiter.EnabledIf;
import org.springframework.test.context.TestConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * L2-7: GraphIndexer 索引基准 - 索引吞吐 + 实体/关系密度
 * 需要 Neo4j + Qdrant + LLM API (OPENAI_API_KEY)
 */
@Slf4j
@SpringBootTest
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@RequiredArgsConstructor
@EnabledIf("#{T(com.github.lightrag.benchmark.BenchEnv).neo4jUp() && T(com.github.lightrag.benchmark.BenchEnv).qdrantUp()}")
public class GraphIndexerBench {

    private final GraphIndexer graphIndexer;

    @Test
    void index_mediumCorpus() {
        BenchData.Corpus corpus = BenchData.medium();
        List<Long> samples = new ArrayList<>();
        // 分块索引: 一次全量,统计每批耗时
        int batch = 10;
        List<Chunk> chunks = corpus.chunks();
        for (int i = 0; i < chunks.size(); i += batch) {
            List<Chunk> sub = chunks.subList(i, Math.min(i + batch, chunks.size()));
            long start = System.currentTimeMillis();
            graphIndexer.index(sub);
            samples.add(System.currentTimeMillis() - start);
        }
        BenchmarkStats.save("L2-GraphIndexer-batch10", BenchmarkStats.compute(samples));
        log.info("[kxj: GraphIndexerBench - 总chunk数={}, 批次耗时样例数={}]", chunks.size(), samples.size());
        BenchmarkReporter.generate();
    }
}
