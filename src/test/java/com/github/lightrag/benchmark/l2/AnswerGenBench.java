package com.github.lightrag.benchmark.l2;

import com.github.lightrag.benchmark.BenchData;
import com.github.lightrag.benchmark.BenchmarkReporter;
import com.github.lightrag.benchmark.BenchmarkStats;
import com.github.lightrag.core.AnswerGenerator;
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

/**
 * L2-9: AnswerGenerator 基准 - 生成延迟 + 上下文预算截断
 * 需要 Neo4j + Qdrant + LLM API (OPENAI_API_KEY)
 */
@Slf4j
@SpringBootTest
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@RequiredArgsConstructor
@EnabledIf("#{T(com.github.lightrag.benchmark.BenchEnv).neo4jUp() && T(com.github.lightrag.benchmark.BenchEnv).qdrantUp()}")
public class AnswerGenBench {

    private final DualLevelRetriever retriever;
    private final AnswerGenerator answerGenerator;

    @Test
    void generate_answers() {
        BenchData.Corpus corpus = BenchData.medium();
        List<BenchData.Query> queries = corpus.queries().subList(0, Math.min(8, corpus.queries().size()));
        List<Long> samples = new ArrayList<>();

        for (BenchData.Query q : queries) {
            RetrieveResult result = retriever.retrieve(q.query(), "hybrid");
            long start = System.currentTimeMillis();
            answerGenerator.generate(q.query(), result);
            samples.add(System.currentTimeMillis() - start);
            log.info("[kxj: AnswerGenBench - {} 生成耗时{}ms]", q.id(), System.currentTimeMillis() - start);
        }

        BenchmarkStats.save("L2-AnswerGenerator", BenchmarkStats.compute(samples));
        BenchmarkReporter.generate();
    }
}
