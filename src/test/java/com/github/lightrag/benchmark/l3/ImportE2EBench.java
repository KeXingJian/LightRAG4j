package com.github.lightrag.benchmark.l3;

import com.github.lightrag.benchmark.BenchData;
import com.github.lightrag.benchmark.BenchmarkReporter;
import com.github.lightrag.benchmark.BenchmarkStats;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.junit.jupiter.EnabledIf;
import org.springframework.test.context.TestConstructor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * L3-10: 导入端到端基准 - 并发/顺序导入中文语料
 * 需要全栈: Neo4j + Qdrant + PostgreSQL + MinIO + LLM API
 */
@Slf4j
@SpringBootTest
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@RequiredArgsConstructor
@EnabledIf("#{T(com.github.lightrag.benchmark.BenchEnv).neo4jUp() && T(com.github.lightrag.benchmark.BenchEnv).qdrantUp()}")
public class ImportE2EBench {

    private final WebApplicationContext context;

    @Test
    void import_mediumCorpus() throws Exception {
        MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
        BenchData.Corpus corpus = BenchData.medium();
        StringBuilder sb = new StringBuilder();
        corpus.chunks().forEach(c -> sb.append(c.getContent()).append("\n\n"));
        byte[] content = sb.toString().getBytes(StandardCharsets.UTF_8);

        List<Long> samples = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            MockMultipartFile file = new MockMultipartFile(
                    "files", "bench-corpus-" + i + ".txt", "text/plain", content);
            long start = System.currentTimeMillis();
            mockMvc.perform(multipart("/api/v1/rag/import").file(file))
                    .andExpect(status().isOk());
            samples.add(System.currentTimeMillis() - start);
        }
        BenchmarkStats.save("L3-Import-E2E", BenchmarkStats.compute(samples));
        BenchmarkReporter.generate();
    }
}
