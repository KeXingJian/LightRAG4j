package com.github.lightrag.core;

import com.github.lightrag.config.AppConfig;
import com.github.lightrag.model.Entity;
import com.github.lightrag.model.Relation;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * RRF (Reciprocal Rank Fusion) 排名融合引擎
 * 公式: score(d) = Σ 1/(K + rank_i(d))
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RrfFusionEngine {

    private final AppConfig.LightRagProperties props;

    public List<Entity> fuseEntities(List<List<Entity>> results, int topK) {
        log.info("[kxj: RRF融合实体 - 输入{}路, 目标topK={}]", results.size(), topK);
        int k = props.getSemantic().getRrfFusion().getK();
        Map<String, Double> scores = new HashMap<>();
        Map<String, Entity> idToEntity = new HashMap<>();

        for (List<Entity> retrieverResult : results) {
            for (int rank = 0; rank < retrieverResult.size(); rank++) {
                Entity e = retrieverResult.get(rank);
                scores.merge(e.getName(), 1.0 / (k + rank + 1), Double::sum);
                idToEntity.putIfAbsent(e.getName(), e);
            }
        }

        List<Entity> fused = scores.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                .limit(topK)
                .map(e -> idToEntity.get(e.getKey()))
                .toList();
        log.info("[kxj: RRF融合实体完成 - 输出{}个]", fused.size());
        return fused;
    }

    public List<Relation> fuseRelations(List<List<Relation>> results, int topK) {
        log.info("[kxj: RRF融合关系 - 输入{}路, 目标topK={}]", results.size(), topK);
        int k = props.getSemantic().getRrfFusion().getK();
        Map<String, Double> scores = new HashMap<>();
        Map<String, Relation> idToRelation = new HashMap<>();

        for (List<Relation> retrieverResult : results) {
            for (int rank = 0; rank < retrieverResult.size(); rank++) {
                Relation r = retrieverResult.get(rank);
                String key = relationKey(r);
                scores.merge(key, 1.0 / (k + rank + 1), Double::sum);
                idToRelation.putIfAbsent(key, r);
            }
        }

        List<Relation> fused = scores.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                .limit(topK)
                .map(e -> idToRelation.get(e.getKey()))
                .toList();
        log.info("[kxj: RRF融合关系完成 - 输出{}个]", fused.size());
        return fused;
    }

    private static String relationKey(Relation r) {
        String a = r.getSource();
        String b = r.getTarget();
        return a.compareTo(b) <= 0 ? a + "||" + b : b + "||" + a;
    }
}
