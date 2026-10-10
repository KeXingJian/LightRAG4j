package com.github.lightrag.benchmark.l0;

import com.github.lightrag.benchmark.BenchmarkStats;
import com.github.lightrag.config.AppConfig;
import com.github.lightrag.core.GraphIndexer;
import com.github.lightrag.core.SemanticChunker;
import com.github.lightrag.llm.LlmClient;
import com.github.lightrag.prompt.Prompts;
import com.github.lightrag.storage.Neo4jGraphStorage;
import com.github.lightrag.storage.VectorStorage;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * L0-3: LLM Tuple 输出解析基准 - GraphIndexer.parseTupleOutput (反射调用私有方法)
 * 纯 JVM,Mock 依赖,CI 可跑
 */
@Slf4j
public class TupleParserBench {

    private static final GraphIndexer indexer = initIndexer();
    private static final Method parseMethod = initParseMethod();
    private static final int SAMPLES = 50;

    private static GraphIndexer initIndexer() {
        AppConfig.LightRagProperties props = new AppConfig.LightRagProperties();
        LlmClient llm = Mockito.mock(LlmClient.class);
        SemanticChunker chunker = Mockito.mock(SemanticChunker.class);
        Neo4jGraphStorage storage = Mockito.mock(Neo4jGraphStorage.class);
        VectorStorage vectorStorage = Mockito.mock(VectorStorage.class);
        return new GraphIndexer(llm, chunker, storage, vectorStorage, props);
    }

    private static Method initParseMethod() {
        try {
            Method m = GraphIndexer.class.getDeclaredMethod("parseTupleOutput", String.class, String.class);
            m.setAccessible(true);
            return m;
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException("parseTupleOutput 方法不存在", e);
        }
    }

    private static final String TUPLE_OUTPUT =
            "entity" + Prompts.TUPLE_DELIMITER + "张伟" + Prompts.TUPLE_DELIMITER + "Person"
                    + Prompts.TUPLE_DELIMITER + "星海科技的核心工程师" + "\n"
                    + "entity" + Prompts.TUPLE_DELIMITER + "星海科技" + Prompts.TUPLE_DELIMITER + "Organization"
                    + Prompts.TUPLE_DELIMITER + "专注分布式系统研发" + "\n"
                    + "relation" + Prompts.TUPLE_DELIMITER + "张伟" + Prompts.TUPLE_DELIMITER + "星海科技"
                    + Prompts.TUPLE_DELIMITER + "任职,合作" + Prompts.TUPLE_DELIMITER + "张伟担任星海科技技术负责人" + "\n"
                    + "entity" + Prompts.TUPLE_DELIMITER + "图神经网络" + Prompts.TUPLE_DELIMITER + "Concept"
                    + Prompts.TUPLE_DELIMITER + "用于知识图谱建模的深度学习模型" + "\n"
                    + Prompts.COMPLETION_DELIMITER;

    @Test
    void parseTuple_standard() throws Exception {
        List<Long> samples = new ArrayList<>();
        for (int s = 0; s < SAMPLES; s++) {
            long start = System.nanoTime();
            for (int i = 0; i < 50; i++) {
                parseMethod.invoke(indexer, TUPLE_OUTPUT, "chunk-test");
            }
            samples.add((System.nanoTime() - start) / 1_000_000);
        }
        BenchmarkStats.save("L0-TupleParser-Standard", BenchmarkStats.compute(samples));
    }

    @Test
    void parseTuple_damaged() throws Exception {
        // 模拟 13 种分隔符损坏模式
        StringBuilder sb = new StringBuilder();
        sb.append("entity<|#|>实体A<|#|>Person<|#|>描述A\n");
        sb.append("entity<|##|>实体B<|#|>Org<|#|>描述B\n");        // <|##|>
        sb.append("entity<#|>实体C<|#|>Org<|#|>描述C\n");          // <#|>
        sb.append("entity<|#>实体D<|#|>Org<|#|>描述D\n");          // <|#>
        sb.append("relation<|#|>实体A<|#|>实体B<|#|>关系1,合作<|#|>描述R1\n");
        sb.append(Prompts.COMPLETION_DELIMITER);
        String damaged = sb.toString();

        List<Long> samples = new ArrayList<>();
        for (int s = 0; s < SAMPLES; s++) {
            long start = System.nanoTime();
            for (int i = 0; i < 50; i++) {
                parseMethod.invoke(indexer, damaged, "chunk-damaged");
            }
            samples.add((System.nanoTime() - start) / 1_000_000);
        }
        BenchmarkStats.save("L0-TupleParser-Damaged", BenchmarkStats.compute(samples));
    }
}
