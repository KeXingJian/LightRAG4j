package com.github.lightrag.core;


import com.github.lightrag.config.AppConfig;
import com.github.lightrag.llm.LlmClient;
import com.github.lightrag.model.*;
import com.github.lightrag.prompt.Prompts;
import com.github.lightrag.storage.Neo4jGraphStorage;
import com.github.lightrag.storage.QdrantVectorStorage;
import com.github.lightrag.storage.VectorStorage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static com.github.lightrag.utils.LightRAGUtils.containsChinese;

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
    private final Neo4jGraphStorage storage;
    private final VectorStorage vectorStorage;
    private final RrfFusionEngine rrfFusion;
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
        // 1. 提取关键词 (始终提取 hl + ll，由 mode 决定使用哪些)
        Keywords keywords = extractKeywords(query);
        log.info("[kxj: 关键词提取完成 - high:{} low:{}]",
                keywords.getHighLevel(), keywords.getLowLevel());

        return switch (mode) {
            case "local" -> retrieveLocal(keywords);
            case "global" -> retrieveGlobal(keywords);
            case "hybrid" -> retrieveHybrid(keywords);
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
        List<Entity> localEntities = retrieveEntitiesByVector(keywords);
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
        List<Relation> globalRelations = retrieveRelationsByVector(keywords);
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
        List<Entity> localEntities = retrieveEntitiesByVector(keywords);
        if (localEntities.isEmpty()) {
            localEntities = storage.queryEntitiesByKeywords(keywords.getLowLevel(), TOP_K_ENTITIES);
        }
        log.info("[kxj: Hybrid-Local - 向量匹配实体 {} ]", localEntities.size());

        List<String> localEntityNames = localEntities.stream().map(Entity::getName).distinct().toList();
        List<Relation> localRelations = localEntityNames.isEmpty()
                ? Collections.emptyList()
                : storage.getNeighborRelations(localEntityNames);
        log.info("[kxj: Hybrid-Local - 实体扩展关系 {} ]", localRelations.size());

        // ---- Global 路径: 关系优先 ----
        List<Relation> globalRelations = retrieveRelationsByVector(keywords);
        if (globalRelations.isEmpty()) {
            globalRelations = storage.queryRelationsByKeywords(keywords.getHighLevel(), TOP_K_RELATIONS);
        }
        log.info("[kxj: Hybrid-Global - 向量匹配关系 {} ]", globalRelations.size());

        Set<String> globalEntityNames = new HashSet<>();
        globalRelations.forEach(r -> {
            globalEntityNames.add(r.getSource());
            globalEntityNames.add(r.getTarget());
        });
        List<Entity> globalEntities = globalEntityNames.isEmpty()
                ? Collections.emptyList()
                : storage.getEntitiesByNames(new ArrayList<>(globalEntityNames));
        log.info("[kxj: Hybrid-Global - 关系扩展实体 {} ]", globalEntities.size());

        // ---- Text 路径: Neo4j 全文检索 ----
        String rawQuery = keywords.getRawQuery();
        List<Entity> textEntities = storage.searchEntitiesFulltext(rawQuery, TOP_K_ENTITIES);
        List<Relation> textRelations = storage.searchRelationsFulltext(rawQuery, TOP_K_RELATIONS);
        List<Chunk> textChunks = storage.searchChunksFulltext(rawQuery, TOP_K_ENTITIES);
        log.info("[kxj: Hybrid-Text - 全文检索 实体:{} 关系:{} 原文:{}]",
                textEntities.size(), textRelations.size(), textChunks.size());


        // ---- Passage 路径: 段落级向量检索 ----
        List<PassageResult> passageResults = Collections.emptyList();

        try {
            List<Float> queryVec = llm.embed(rawQuery);
            int passageTopK = props.getSemantic().getPassageLevel().getTopK();
            passageResults = vectorStorage.searchPassages(queryVec, passageTopK);
            log.info("[kxj: Hybrid-Passage - 段落检索 {} ]", passageResults.size());
        } catch (Exception e) {
            log.warn("[kxj: 段落向量检索失败]", e);
        }


        // ---- 融合: RRF 或 Round-Robin ----
        List<Entity> mergedEntities;
        List<Relation> mergedRelations;

        List<List<Entity>> entityLists = new ArrayList<>();
        entityLists.add(localEntities);
        entityLists.add(globalEntities);
        if (!textEntities.isEmpty()) entityLists.add(textEntities);
        mergedEntities = rrfFusion.fuseEntities(entityLists, TOP_K_ENTITIES * 2);

        List<List<Relation>> relationLists = new ArrayList<>();
        relationLists.add(localRelations);
        relationLists.add(globalRelations);
        if (!textRelations.isEmpty()) relationLists.add(textRelations);
        mergedRelations = rrfFusion.fuseRelations(relationLists, TOP_K_RELATIONS * 2);
        log.info("[kxj: Hybrid合并 - RRF融合 实体:{} 关系:{}]", mergedEntities.size(), mergedRelations.size());

//        // ---- 邻居扩展: 基于合并后的实体再扩展一跳 ----
//        List<String> allEntityNames = mergedEntities.stream().map(Entity::getName).distinct().toList();
//        List<Entity> neighborEntities = storage.getNeighborEntities(allEntityNames);
//        List<Relation> neighborRelations = storage.getNeighborRelations(allEntityNames);
//        log.info("[kxj: Hybrid合并 - 邻居扩展 实体:{} 关系:{}]", neighborEntities, neighborRelations);

        Set<Entity> finalEntities = new LinkedHashSet<>(mergedEntities);
//        finalEntities.addAll(neighborEntities);

        Set<Relation> finalRelations = new LinkedHashSet<>(mergedRelations);
//        finalRelations.addAll(neighborRelations);

        return buildResult(new ArrayList<>(finalEntities), new ArrayList<>(finalRelations), textChunks, passageResults);
    }

    private RetrieveResult buildResult(List<Entity> entities, List<Relation> relations) {
        return buildResult(entities, relations, Collections.emptyList(), Collections.emptyList());
    }

    private RetrieveResult buildResult(List<Entity> entities, List<Relation> relations, List<Chunk> extraChunks, List<com.github.lightrag.model.PassageResult> passages) {
        Set<String> chunkIds = new HashSet<>();
        entities.forEach(e -> chunkIds.addAll(e.getSourceChunkIds()));
        relations.forEach(r -> chunkIds.addAll(r.getSourceChunkIds()));
        List<Chunk> chunks = new ArrayList<>(storage.getChunksByIds(new ArrayList<>(chunkIds)));

        // 合并全文检索召回的 chunk（去重）
        if (!extraChunks.isEmpty()) {
            Set<String> existingIds = chunks.stream().map(Chunk::getId).collect(Collectors.toSet());
            for (Chunk c : extraChunks) {
                if (existingIds.add(c.getId())) {
                    chunks.add(c);
                }
            }
        }

        log.info("[kxj: 检索完成 - 实体:{} 关系:{} 原文:{} 段落:{}]", entities.size(), relations.size(), chunks.size(), passages.size());

        return RetrieveResult.builder()
                .entities(entities)
                .relations(relations)
                .chunks(chunks)
                .passages(passages)
                .build();
    }

    private List<Entity> retrieveEntitiesByVector(Keywords keywords) {

        // 预过滤候选
        Set<String> candidates = storage.filterEntityCandidates(
                keywords.getLowLevel(), null,
                props.getSemantic().getPreFiltering().getCandidateLimit());
        log.info("[kxj: 实体预过滤 - 候选{}个]", candidates.size());


        try {
            String rawQuery = keywords.getRawQuery();
            String kwText = String.join(" ", keywords.getLowLevel());
            log.info("[kxj: Query Vector Builder - 并行embed rawQuery和keywords]");
            CompletableFuture<List<Float>> rawVecFuture =
                    CompletableFuture.supplyAsync(() -> llm.embed(rawQuery));
            CompletableFuture<List<Float>> kwVecFuture =
                    CompletableFuture.supplyAsync(() -> llm.embed(kwText));
            List<Float> queryVec1 = rawVecFuture.join();
            List<Float> queryVec2 = kwVecFuture.join();


            List<List<Entity>> allResults = new ArrayList<>();

            if (queryVec1 != null) {
                List<String> nameMatches1 = vectorStorage.searchEntities(
                        QdrantVectorStorage.VECTOR_NAME, queryVec1, TOP_K_ENTITIES, candidates);
                List<String> descMatches1 = vectorStorage.searchEntities(
                        QdrantVectorStorage.VECTOR_DESCRIPTION, queryVec1, TOP_K_ENTITIES, candidates);
                allResults.add(storage.getEntitiesByNames(nameMatches1));
                allResults.add(storage.getEntitiesByNames(descMatches1));
            }
            if (queryVec2 != null) {
                List<String> nameMatches2 = vectorStorage.searchEntities(
                        QdrantVectorStorage.VECTOR_NAME, queryVec2, TOP_K_ENTITIES, candidates);
                List<String> descMatches2 = vectorStorage.searchEntities(
                        QdrantVectorStorage.VECTOR_DESCRIPTION, queryVec2, TOP_K_ENTITIES, candidates);
                allResults.add(storage.getEntitiesByNames(nameMatches2));
                allResults.add(storage.getEntitiesByNames(descMatches2));
            }


            return rrfFusion.fuseEntities(allResults, TOP_K_ENTITIES);
        } catch (Exception e) {
            log.warn("[kxj: 实体向量检索失败, fallback到legacy]", e);
            return legacyRetrieveEntitiesByVector(keywords.getLowLevel(), candidates);
        }
    }

    private List<Entity> legacyRetrieveEntitiesByVector(List<String> keywords, Set<String> candidates) {
        if (keywords == null || keywords.isEmpty()) return Collections.emptyList();
        try {
            String queryText = String.join(" ", keywords);
            List<Float> vec = llm.embed(queryText);
            List<String> entityNames = vectorStorage.searchEntities(vec, TOP_K_ENTITIES, candidates);
            return storage.getEntitiesByNames(entityNames);
        } catch (Exception e) {
            log.warn("[kxj: 实体向量检索失败, fallback到regex]", e);
            return Collections.emptyList();
        }
    }

    private List<Relation> retrieveRelationsByVector(Keywords keywords) {

        // 预过滤候选
        Set<String> candidates = storage.filterRelationCandidates(
                keywords.getHighLevel(),
                props.getSemantic().getPreFiltering().getCandidateLimit());
        log.info("[kxj: 关系预过滤 - 候选{}个]", candidates.size());


        try {

            String rawQuery = keywords.getRawQuery();
            String kwText = String.join(" ", keywords.getHighLevel());
            log.info("[kxj: Query Vector Builder - 并行embed rawQuery和keywords(关系)]");
            CompletableFuture<List<Float>> rawVecFuture =
                    CompletableFuture.supplyAsync(() -> llm.embed(rawQuery));
            CompletableFuture<List<Float>> kwVecFuture =
                    CompletableFuture.supplyAsync(() -> llm.embed(kwText));
            List<Float> queryVec1 = rawVecFuture.join();
            List<Float> queryVec2 = kwVecFuture.join();


            List<List<Relation>> allResults = new ArrayList<>();

            if (queryVec1 != null) {
                List<String[]> kwPairs1 = vectorStorage.searchRelations(
                        QdrantVectorStorage.VECTOR_KEYWORDS, queryVec1, TOP_K_RELATIONS, candidates);
                List<String[]> descPairs1 = vectorStorage.searchRelations(
                        QdrantVectorStorage.VECTOR_DESCRIPTION, queryVec1, TOP_K_RELATIONS, candidates);
                allResults.add(storage.getRelationsByPairs(kwPairs1));
                allResults.add(storage.getRelationsByPairs(descPairs1));
            }
            if (queryVec2 != null) {
                List<String[]> kwPairs2 = vectorStorage.searchRelations(
                        QdrantVectorStorage.VECTOR_KEYWORDS, queryVec2, TOP_K_RELATIONS, candidates);
                List<String[]> descPairs2 = vectorStorage.searchRelations(
                        QdrantVectorStorage.VECTOR_DESCRIPTION, queryVec2, TOP_K_RELATIONS, candidates);
                allResults.add(storage.getRelationsByPairs(kwPairs2));
                allResults.add(storage.getRelationsByPairs(descPairs2));
            }


            return rrfFusion.fuseRelations(allResults, TOP_K_RELATIONS);
        } catch (Exception e) {
            log.warn("[kxj: 关系向量检索失败, fallback到legacy]", e);
            return legacyRetrieveRelationsByVector(keywords.getHighLevel(), candidates);
        }
    }

    private List<Relation> legacyRetrieveRelationsByVector(List<String> keywords, Set<String> candidates) {
        if (keywords == null || keywords.isEmpty()) return Collections.emptyList();
        try {
            String queryText = String.join(" ", keywords);
            List<Float> vec = llm.embed(queryText);
            List<String[]> pairs = vectorStorage.searchRelations(vec, TOP_K_RELATIONS, candidates);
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
    private Keywords extractKeywords(String query) {
        try {
            String language = containsChinese(query) ? "Chinese" : "English";
            String prompt = Prompts.keywordsExtract(query, language);
            String output = llm.complete(prompt);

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
                    .rawQuery(query)
                    .build();
        } catch (Exception e) {
            log.error("[kxj: 关键词提取失败]", e);
            return Keywords.builder()
                    .highLevel(Collections.emptyList())
                    .lowLevel(List.of(query))
                    .build();
        }
    }


}
