package com.github.lightrag.benchmark.l1;

import com.github.lightrag.benchmark.BenchData;
import com.github.lightrag.benchmark.BenchmarkReporter;
import com.github.lightrag.benchmark.BenchmarkStats;
import com.github.lightrag.model.Entity;
import com.github.lightrag.model.Relation;
import com.github.lightrag.storage.Neo4jGraphStorage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.junit.jupiter.EnabledIf;
import org.springframework.test.context.TestConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * L1-5: Neo4j 存储基准 - upsert / 全文检索 / 邻居扩展 / 候选过滤
 * 需要 Neo4j 运行 (docker-compose up -d)
 */
@Slf4j
@SpringBootTest
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@RequiredArgsConstructor
@EnabledIf("#{T(com.github.lightrag.benchmark.BenchEnv).neo4jUp()}")
public class Neo4jStorageBench {

    private final Neo4jGraphStorage storage;
    private static final int SAMPLES = 20;

    @Test
    void upsertEntity_1000() {
        BenchData.Corpus corpus = BenchData.medium();
        List<Long> samples = new ArrayList<>();
        List<Entity> entities = corpus.entities();
        for (int s = 0; s < SAMPLES; s++) {
            long start = System.currentTimeMillis();
            for (Entity e : entities) {
                storage.upsertEntity(e);
            }
            samples.add(System.currentTimeMillis() - start);
        }
        BenchmarkStats.save("L1-Neo4j-upsertEntity-1000", BenchmarkStats.compute(samples));
        BenchmarkReporter.generate();
    }

    @Test
    void upsertRelation_260() {
        BenchData.Corpus corpus = BenchData.medium();
        List<Relation> relations = corpus.relations();
        // upsertRelation 依赖源/目标实体已存在 (Cypher MATCH),先建实体
        for (Entity e : corpus.entities()) {
            storage.upsertEntity(e);
        }
        List<Long> samples = new ArrayList<>();
        for (int s = 0; s < SAMPLES; s++) {
            long start = System.currentTimeMillis();
            for (Relation r : relations) {
                storage.upsertRelation(r);
            }
            samples.add(System.currentTimeMillis() - start);
        }
        BenchmarkStats.save("L1-Neo4j-upsertRelation-260", BenchmarkStats.compute(samples));
        BenchmarkReporter.generate();
    }

    @Test
    void fulltextSearch() {
        List<Long> samples = new ArrayList<>();
        for (int s = 0; s < SAMPLES; s++) {
            long start = System.currentTimeMillis();
            storage.searchEntitiesFulltext("张伟", 10);
            storage.searchRelationsFulltext("合作", 10);
            samples.add(System.currentTimeMillis() - start);
        }
        BenchmarkStats.save("L1-Neo4j-fulltextSearch", BenchmarkStats.compute(samples));
        BenchmarkReporter.generate();
    }

    @Test
    void neighborExpansion() {
        List<String> names = List.of("张伟", "李娜", "星海科技");
        List<Long> samples = new ArrayList<>();
        for (int s = 0; s < SAMPLES; s++) {
            long start = System.currentTimeMillis();
            storage.getNeighborEntities(names);
            storage.getNeighborRelations(names);
            samples.add(System.currentTimeMillis() - start);
        }
        BenchmarkStats.save("L1-Neo4j-neighborExpansion", BenchmarkStats.compute(samples));
        BenchmarkReporter.generate();
    }
}
