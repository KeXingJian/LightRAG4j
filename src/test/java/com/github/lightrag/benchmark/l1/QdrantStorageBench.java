package com.github.lightrag.benchmark.l1;

import com.github.lightrag.benchmark.BenchData;
import com.github.lightrag.benchmark.BenchmarkReporter;
import com.github.lightrag.benchmark.BenchmarkStats;
import com.github.lightrag.model.Entity;
import com.github.lightrag.model.Relation;
import com.github.lightrag.storage.QdrantVectorStorage;
import com.github.lightrag.storage.VectorStorage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.junit.jupiter.EnabledIf;
import org.springframework.test.context.TestConstructor;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * L1-6: Qdrant 存储基准 - upsert / search / 预过滤对比
 * 需要 Qdrant 运行 (docker-compose up -d)
 */
@Slf4j
@SpringBootTest
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@RequiredArgsConstructor
@EnabledIf("#{T(com.github.lightrag.benchmark.BenchEnv).qdrantUp()}")
public class QdrantStorageBench {

    private final VectorStorage vectorStorage;
    private static final int SAMPLES = 20;
    private static final int DIM = 1024;

    @Test
    void upsertEntityVectors() {
        BenchData.Corpus corpus = BenchData.medium();
        List<Entity> entities = corpus.entities();
        List<Long> samples = new ArrayList<>();
        for (int s = 0; s < SAMPLES; s++) {
            long start = System.currentTimeMillis();
            for (Entity e : entities) {
                vectorStorage.upsertEntityVectors(e.getName(), Map.of(
                        QdrantVectorStorage.VECTOR_NAME, randVec(e.getName()),
                        QdrantVectorStorage.VECTOR_DESCRIPTION, randVec(e.getDescription())
                ));
            }
            samples.add(System.currentTimeMillis() - start);
        }
        BenchmarkStats.save("L1-Qdrant-upsertEntities", BenchmarkStats.compute(samples));
        BenchmarkReporter.generate();
    }

    @Test
    void searchEntities() {
        List<Float> query = randVec("查询向量");
        List<Long> samples = new ArrayList<>();
        for (int s = 0; s < SAMPLES; s++) {
            long start = System.currentTimeMillis();
            vectorStorage.searchEntities(QdrantVectorStorage.VECTOR_NAME, query, 10);
            samples.add(System.currentTimeMillis() - start);
        }
        BenchmarkStats.save("L1-Qdrant-searchEntities", BenchmarkStats.compute(samples));
        BenchmarkReporter.generate();
    }

    @Test
    void searchRelations() {
        BenchData.Corpus corpus = BenchData.medium();
        List<Relation> relations = corpus.relations();
        // 预过滤候选 (与检索逻辑一致)
        Map<String, List<Float>> upserts = new HashMap<>();
        for (Relation r : relations.subList(0, Math.min(50, relations.size()))) {
            upserts.put(r.getSource() + "|<>|" + r.getTarget(), randVec(r.getDescription()));
        }
        java.util.Set<String> candidates = upserts.keySet();
        List<Float> query = randVec("关系查询");

        List<Long> fullSamples = new ArrayList<>();
        List<Long> prefSamples = new ArrayList<>();
        for (int s = 0; s < SAMPLES; s++) {
            long start = System.currentTimeMillis();
            vectorStorage.searchRelations(QdrantVectorStorage.VECTOR_DESCRIPTION, query, 10);
            fullSamples.add(System.currentTimeMillis() - start);

            start = System.currentTimeMillis();
            vectorStorage.searchRelations(QdrantVectorStorage.VECTOR_DESCRIPTION, query, 10, candidates);
            prefSamples.add(System.currentTimeMillis() - start);
        }
        BenchmarkStats.save("L1-Qdrant-searchRelations-full", BenchmarkStats.compute(fullSamples));
        BenchmarkStats.save("L1-Qdrant-searchRelations-prefilter", BenchmarkStats.compute(prefSamples));
        BenchmarkReporter.generate();
    }

    private static List<Float> randVec(String seed) {
        Random rnd = new Random(seed.hashCode());
        List<Float> v = new ArrayList<>(DIM);
        for (int i = 0; i < DIM; i++) v.add(rnd.nextFloat());
        return v;
    }
}
