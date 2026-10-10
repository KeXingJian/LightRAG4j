package com.github.lightrag.benchmark.l0;

import com.github.lightrag.benchmark.BenchmarkStats;
import com.github.lightrag.config.AppConfig;
import com.github.lightrag.core.RrfFusionEngine;
import com.github.lightrag.model.Entity;
import com.github.lightrag.model.Relation;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * L0-2: RRF 融合基准 - fuseEntities / fuseRelations
 * 纯 JVM,无外部依赖,CI 可跑
 */
@Slf4j
public class RrfFusionBench {

    private static final RrfFusionEngine engine = new RrfFusionEngine(new AppConfig.LightRagProperties());
    private static final int SAMPLES = 30;

    @Test
    void fuseEntities_3routes_50each() {
        List<List<Entity>> routes = new ArrayList<>();
        for (int r = 0; r < 3; r++) {
            List<Entity> list = new ArrayList<>();
            for (int i = 0; i < 50; i++) {
                list.add(Entity.builder()
                        .name("实体" + (i + r * 30))
                        .type("Concept")
                        .description("实体" + (i + r * 30) + " 的描述")
                        .build());
            }
            routes.add(list);
        }
        List<Long> samples = new ArrayList<>();
        for (int s = 0; s < SAMPLES; s++) {
            long start = System.nanoTime();
            engine.fuseEntities(routes, 20);
            samples.add((System.nanoTime() - start) / 1_000_000);
        }
        BenchmarkStats.save("L0-RrfFusion-Entities", BenchmarkStats.compute(samples));
    }

    @Test
    void fuseRelations_3routes_50each() {
        List<List<Relation>> routes = new ArrayList<>();
        for (int r = 0; r < 3; r++) {
            List<Relation> list = new ArrayList<>();
            for (int i = 0; i < 50; i++) {
                list.add(Relation.builder()
                        .source("源" + (i + r * 30))
                        .target("目标" + ((i + r * 30 + 1) % 100))
                        .description("关系描述")
                        .build());
            }
            routes.add(list);
        }
        List<Long> samples = new ArrayList<>();
        for (int s = 0; s < SAMPLES; s++) {
            long start = System.nanoTime();
            engine.fuseRelations(routes, 20);
            samples.add((System.nanoTime() - start) / 1_000_000);
        }
        BenchmarkStats.save("L0-RrfFusion-Relations", BenchmarkStats.compute(samples));
    }
}
