package com.github.lightrag.core;


import com.github.lightrag.config.AppConfig;
import com.github.lightrag.llm.LlmClient;
import com.github.lightrag.model.*;
import com.github.lightrag.prompt.Prompts;
import com.github.lightrag.storage.Neo4jGraphStorage;
import com.github.lightrag.storage.VectorStorage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 双层检索器: Low-level(向量匹配实体) + High-level(向量匹配关系) + 一跳邻居扩展
 * <p>
 * 支持三种检索模式 (对齐港大原版):
 * <ul>
 *   <li><b>local</b>: 实体优先 — ll_keywords 向量搜索实体 → 扩展关联关系 → 邻居扩展</li>
 *   <li><b>global</b>: 关系优先 — hl_keywords 向量搜索关系 → 拉取关联实体 → 邻居扩展</li>
 *   <li><b>hybrid</b>: local + global 合并 — 分别执行 local 和 global，Round-Robin 交替合并，
 *       实体按 name 去重，关系按 sorted(source,target) 去重</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DualLevelRetriever {

    private final LlmClient llm;
    private final LlmCacheService llmCacheService;
    private final Neo4jGraphStorage storage;
    private final VectorStorage vectorStorage;
    private final AppConfig.LightRagProperties props;

    private static final int TOP_K_ENTITIES = 10;
    private static final int TOP_K_RELATIONS = 10;

    /**
     * 执行检索 (指定模式)
     *
     * @param query 用户查询
     * @param mode  检索模式: "local" / "global" / "hybrid"
     */
    public RetrieveResult retrieve(String query, String mode) {
        log.info("[kxj: 开始检索 mode={} query={}]", mode, query);

        // 1. 提取关键词 (始终提取 hl + ll，由 mode 决定使用哪些)
        Keywords keywords = extractKeywords(query, mode);
        log.info("[kxj: 关键词提取完成 - high:{} low:{}]",
                keywords.getHighLevel(), keywords.getLowLevel());

        return switch (mode) {
            case "local" -> retrieveLocal(keywords);
            case "global" -> retrieveGlobal( keywords);
            case "hybrid" -> retrieveHybrid( keywords);
            default -> {
                log.warn("[kxj: 未知检索模式 '{}', 回退到 hybrid]", mode);
                yield retrieveHybrid(keywords);
            }
        };
    }

    /**
     * Local 模式: 实体优先检索
     * ll_keywords → 向量搜索实体 → 扩展关联关系 → 邻居扩展
     */
    private RetrieveResult retrieveLocal(Keywords keywords) {
        log.info("[kxj: Local模式检索 - 实体优先]");

        // 向量搜索实体 (low-level)
        List<Entity> localEntities = retrieveEntitiesByVector(keywords.getLowLevel());
        if (localEntities.isEmpty()) {
            localEntities = storage.queryEntitiesByKeywords(keywords.getLowLevel(), TOP_K_ENTITIES);
        }
        log.info("[kxj: Local模式 - 向量匹配实体 {} 个]", localEntities.size());

        // 从实体扩展：获取这些实体关联的关系
        List<String> entityNames = localEntities.stream().map(Entity::getName).distinct().toList();
        List<Relation> localRelations = storage.getNeighborRelations(entityNames);
        log.info("[kxj: Local模式 - 实体扩展关系 {} 个]", localRelations.size());

        // 邻居扩展
        List<Entity> neighborEntities = storage.getNeighborEntities(entityNames);
        log.info("[kxj: Local模式 - 邻居实体 {} 个]", neighborEntities.size());

        // 合并
        Set<Entity> mergedEntities = new LinkedHashSet<>(localEntities);
        mergedEntities.addAll(neighborEntities);

        Set<Relation> mergedRelations = new LinkedHashSet<>(localRelations);

        return buildResult(new ArrayList<>(mergedEntities), new ArrayList<>(mergedRelations));
    }

    /**
     * Global 模式: 关系优先检索
     * hl_keywords → 向量搜索关系 → 拉取关联实体 → 邻居扩展
     */
    private RetrieveResult retrieveGlobal(Keywords keywords) {
        log.info("[kxj: Global模式检索 - 关系优先]");

        // 向量搜索关系 (high-level)
        List<Relation> globalRelations = retrieveRelationsByVector(keywords.getHighLevel());
        if (globalRelations.isEmpty()) {
            globalRelations = storage.queryRelationsByKeywords(keywords.getHighLevel(), TOP_K_RELATIONS);
        }
        log.info("[kxj: Global模式 - 向量匹配关系 {} 个]", globalRelations.size());

        // 从关系扩展：收集关联实体名 → 拉取实体
        Set<String> relatedEntityNames = new HashSet<>();
        globalRelations.forEach(r -> {
            relatedEntityNames.add(r.getSource());
            relatedEntityNames.add(r.getTarget());
        });
        List<Entity> globalEntities = relatedEntityNames.isEmpty()
                ? Collections.emptyList()
                : storage.getEntitiesByNames(new ArrayList<>(relatedEntityNames));
        log.info("[kxj: Global模式 - 关系扩展实体 {} 个]", globalEntities.size());

        // 邻居扩展
        List<String> allNames = new ArrayList<>(relatedEntityNames);
        globalEntities.forEach(e -> allNames.add(e.getName()));
        List<Entity> neighborEntities = storage.getNeighborEntities(allNames.stream().distinct().toList());
        List<Relation> neighborRelations = storage.getNeighborRelations(allNames.stream().distinct().toList());
        log.info("[kxj: Global模式 - 邻居实体:{} 关系:{}]", neighborEntities.size(), neighborRelations.size());

        // 合并
        Set<Entity> mergedEntities = new LinkedHashSet<>(globalEntities);
        mergedEntities.addAll(neighborEntities);

        Set<Relation> mergedRelations = new LinkedHashSet<>(globalRelations);
        mergedRelations.addAll(neighborRelations);

        return buildResult(new ArrayList<>(mergedEntities), new ArrayList<>(mergedRelations));
    }

    /**
     * Hybrid 模式: Local + Global 合并
     * 分别执行 local 和 global，然后 Round-Robin 交替合并
     */
    private RetrieveResult retrieveHybrid(Keywords keywords) {
        log.info("[kxj: Hybrid模式检索 - local+global合并]");

        // ---- Local 路径: 实体优先 ----
        List<Entity> localEntities = retrieveEntitiesByVector(keywords.getLowLevel());
        if (localEntities.isEmpty()) {
            localEntities = storage.queryEntitiesByKeywords(keywords.getLowLevel(), TOP_K_ENTITIES);
        }
        log.info("[kxj: Hybrid-Local - 向量匹配实体 {} 个]", localEntities.size());

        List<String> localEntityNames = localEntities.stream().map(Entity::getName).distinct().toList();
        List<Relation> localRelations = localEntityNames.isEmpty()
                ? Collections.emptyList()
                : storage.getNeighborRelations(localEntityNames);
        log.info("[kxj: Hybrid-Local - 实体扩展关系 {} 个]", localRelations.size());

        // ---- Global 路径: 关系优先 ----
        List<Relation> globalRelations = retrieveRelationsByVector(keywords.getHighLevel());
        if (globalRelations.isEmpty()) {
            globalRelations = storage.queryRelationsByKeywords(keywords.getHighLevel(), TOP_K_RELATIONS);
        }
        log.info("[kxj: Hybrid-Global - 向量匹配关系 {} 个]", globalRelations.size());

        Set<String> globalEntityNames = new HashSet<>();
        globalRelations.forEach(r -> {
            globalEntityNames.add(r.getSource());
            globalEntityNames.add(r.getTarget());
        });
        List<Entity> globalEntities = globalEntityNames.isEmpty()
                ? Collections.emptyList()
                : storage.getEntitiesByNames(new ArrayList<>(globalEntityNames));
        log.info("[kxj: Hybrid-Global - 关系扩展实体 {} 个]", globalEntities.size());

        // ---- Round-Robin 合并实体: local[0], global[0], local[1], global[1], ... ----
        List<Entity> mergedEntities = roundRobinMergeEntities(localEntities, globalEntities);
        log.info("[kxj: Hybrid合并 - Round-Robin合并实体 {} 个 (local={}, global={})]",
                mergedEntities.size(), localEntities.size(), globalEntities.size());

        // ---- Round-Robin 合并关系 ----
        List<Relation> mergedRelations = roundRobinMergeRelations(localRelations, globalRelations);
        log.info("[kxj: Hybrid合并 - Round-Robin合并关系 {} 个 (local={}, global={})]",
                mergedRelations.size(), localRelations.size(), globalRelations.size());

        // ---- 邻居扩展: 基于合并后的实体再扩展一跳 ----
        List<String> allEntityNames = mergedEntities.stream().map(Entity::getName).distinct().toList();
        List<Entity> neighborEntities = storage.getNeighborEntities(allEntityNames);
        List<Relation> neighborRelations = storage.getNeighborRelations(allEntityNames);
        log.info("[kxj: Hybrid合并 - 邻居扩展 实体:{} 关系:{}]", neighborEntities.size(), neighborRelations.size());

        Set<Entity> finalEntities = new LinkedHashSet<>(mergedEntities);
        finalEntities.addAll(neighborEntities);

        Set<Relation> finalRelations = new LinkedHashSet<>(mergedRelations);
        finalRelations.addAll(neighborRelations);

        return buildResult(new ArrayList<>(finalEntities), new ArrayList<>(finalRelations));
    }

    /**
     * Round-Robin 合并实体列表
     * 交替取 local[0], global[0], local[1], global[1], ...
     * 按 entityName 去重 (local 优先)
     */
    private List<Entity> roundRobinMergeEntities(List<Entity> local, List<Entity> global) {
        List<Entity> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int maxLen = Math.max(local.size(), global.size());

        for (int i = 0; i < maxLen; i++) {
            // 每轮先取 local
            if (i < local.size()) {
                Entity e = local.get(i);
                if (seen.add(e.getName())) {
                    result.add(e);
                }
            }
            // 再取 global
            if (i < global.size()) {
                Entity e = global.get(i);
                if (seen.add(e.getName())) {
                    result.add(e);
                }
            }
        }
        return result;
    }

    /**
     * Round-Robin 合并关系列表
     * 关系视作无向边，去重键 = sorted(source, target)
     */
    private List<Relation> roundRobinMergeRelations(List<Relation> local, List<Relation> global) {
        List<Relation> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int maxLen = Math.max(local.size(), global.size());

        for (int i = 0; i < maxLen; i++) {
            if (i < local.size()) {
                Relation r = local.get(i);
                if (seen.add(relationKey(r))) {
                    result.add(r);
                }
            }
            if (i < global.size()) {
                Relation r = global.get(i);
                if (seen.add(relationKey(r))) {
                    result.add(r);
                }
            }
        }
        return result;
    }

    private static String relationKey(Relation r) {
        String a = r.getSource();
        String b = r.getTarget();
        return a.compareTo(b) <= 0 ? a + "||" + b : b + "||" + a;
    }

    private RetrieveResult buildResult(List<Entity> entities, List<Relation> relations) {
        Set<String> chunkIds = new HashSet<>();
        entities.forEach(e -> chunkIds.addAll(e.getSourceChunkIds()));
        relations.forEach(r -> chunkIds.addAll(r.getSourceChunkIds()));
        List<Chunk> chunks = storage.getChunksByIds(new ArrayList<>(chunkIds));

        log.info("[kxj: 检索完成 - 实体:{} 关系:{} 原文:{}]", entities.size(), relations.size(), chunks.size());

        return RetrieveResult.builder()
                .entities(entities)
                .relations(relations)
                .chunks(chunks)
                .build();
    }

    private List<Entity> retrieveEntitiesByVector(List<String> keywords) {
        if (keywords == null || keywords.isEmpty()) return Collections.emptyList();
        try {
            String queryText = String.join(" ", keywords);
            List<Float> vec = llm.embed(queryText, props.getLlm().getEmbeddingModel());
            List<String> entityNames = vectorStorage.searchEntities(vec, DualLevelRetriever.TOP_K_ENTITIES);
            return storage.getEntitiesByNames(entityNames);
        } catch (Exception e) {
            log.warn("[kxj: 实体向量检索失败, fallback到regex]", e);
            return Collections.emptyList();
        }
    }

    private List<Relation> retrieveRelationsByVector(List<String> keywords) {
        if (keywords == null || keywords.isEmpty()) return Collections.emptyList();
        try {
            String queryText = String.join(" ", keywords);
            List<Float> vec = llm.embed(queryText, props.getLlm().getEmbeddingModel());
            List<String[]> pairs = vectorStorage.searchRelations(vec, DualLevelRetriever.TOP_K_RELATIONS);
            return storage.getRelationsByPairs(pairs);
        } catch (Exception e) {
            log.warn("[kxj: 关系向量检索失败, fallback到regex]", e);
            return Collections.emptyList();
        }
    }

    /**
     * 关键词提取（Tuple格式解析）
     * 输出格式: high<|#|>kw1, kw2, ... \n low<|#|>kw1, kw2, ...
     */
    private Keywords extractKeywords(String query, String mode) {
        try {
            String language = containsChinese(query) ? "Chinese" : "English";
            String prompt = Prompts.keywordsExtract(query, language);
            String output = llmCacheService.completeWithCache(prompt, mode, "keywords", null);

            log.info("[kxj: AI返回关键词Tuple原始输出(前200字符)]:\n{}",
                    output.substring(0, Math.min(200, output.length())));

            List<String> high = new ArrayList<>();
            List<String> low = new ArrayList<>();

            String[] lines = output.split("\n");
            for (String line : lines) {
                line = line.strip();
                if (line.isEmpty()) continue;

                String[] parts = line.split(Pattern.quote(Prompts.TUPLE_DELIMITER), 2);
                if (parts.length < 2) continue;

                String type = parts[0].strip();
                List<String> keywords = Arrays.stream(parts[1].split(","))
                        .map(String::strip)
                        .filter(s -> !s.isEmpty())
                        .collect(Collectors.toList());

                if (type.startsWith("high")) {
                    high = keywords;
                } else if (type.startsWith("low")) {
                    low = keywords;
                }
            }

            return Keywords.builder()
                .highLevel(high)
                .lowLevel(low.isEmpty() ? List.of(query) : low)
                .build();
        } catch (Exception e) {
            log.error("[kxj: 关键词提取失败]", e);
            return Keywords.builder()
                .highLevel(Collections.emptyList())
                .lowLevel(List.of(query))
                .build();
        }
    }

    private boolean containsChinese(String text) {
        for (char c : text.toCharArray()) {
            if (Character.UnicodeBlock.of(c) == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS ||
                Character.UnicodeBlock.of(c) == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A) {
                return true;
            }
        }
        return false;
    }
}
