package com.github.lightrag.benchmark.l3;

import com.github.lightrag.benchmark.BenchData;
import com.github.lightrag.benchmark.BenchmarkReporter;
import com.github.lightrag.benchmark.BenchmarkStats;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.junit.jupiter.EnabledIf;
import org.springframework.test.context.TestConstructor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.util.ArrayList;
import java.util.List;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * L3-11: 查询端到端基准 - 顺序中文查询
 * 需要全栈: Neo4j + Qdrant + PostgreSQL + LLM API
 */
@Slf4j
@SpringBootTest
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@RequiredArgsConstructor
@EnabledIf("#{T(com.github.lightrag.benchmark.BenchEnv).neo4jUp() && T(com.github.lightrag.benchmark.BenchEnv).qdrantUp()}")
public class QueryE2EBench {

    private final WebApplicationContext context;

    @Test
    void query_sequential() throws Exception {
        MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
        BenchData.Corpus corpus = BenchData.medium();
        List<BenchData.Query> queries = corpus.queries().subList(0, Math.min(6, corpus.queries().size()));
        List<Long> samples = new ArrayList<>();

        for (BenchData.Query q : queries) {
            String body = "{\"query\":\"" + q.query() + "\",\"mode\":\"hybrid\"}";
            long start = System.currentTimeMillis();
            mockMvc.perform(post("/api/v1/rag/query")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isOk());
            samples.add(System.currentTimeMillis() - start);
        }
        BenchmarkStats.save("L3-Query-E2E", BenchmarkStats.compute(samples));
        BenchmarkReporter.generate();
    }
}
