package com.github.lightrag.storage;

import com.github.lightrag.model.PassageResult;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 向量存储接口: 实体名和关系关键词的embedding检索
 * 支持 named vectors (多向量字段)
 */
public interface VectorStorage {

    /**
     * 存储实体embedding (单向量, 向后兼容)
     */
    void upsertEntity(String name, List<Float> vector);

    /**
     * 存储关系embedding (单向量, 向后兼容)
     */
    void upsertRelation(String source, String target, List<Float> vector);

    /**
     * 向量搜索相似实体名 (单向量, 向后兼容)
     */
    List<String> searchEntities(List<Float> queryVector, int topK);

    /**
     * 向量搜索相似关系 (单向量, 向后兼容)
     * @return 每对 [source, target]
     */
    List<String[]> searchRelations(List<Float> queryVector, int topK);

    // ---- 多向量字段支持 (named vectors) ----

    /**
     * 存储实体多向量 (如: name_vector, description_vector)
     * @param name 实体名称
     * @param vectors key=vector_name, value=vector
     */
    default void upsertEntityVectors(String name, Map<String, List<Float>> vectors) {
        // 默认实现: 取第一个向量作为兼容fallback
        vectors.values().stream().findFirst().ifPresent(v -> upsertEntity(name, v));
    }

    /**
     * 存储关系多向量 (如: keywords_vector, description_vector)
     * @param source 源实体
     * @param target 目标实体
     * @param vectors key=vector_name, value=vector
     */
    default void upsertRelationVectors(String source, String target, Map<String, List<Float>> vectors) {
        // 默认实现: 取第一个向量作为兼容fallback
        vectors.values().stream().findFirst().ifPresent(v -> upsertRelation(source, target, v));
    }

    /**
     * 使用指定 named vector 搜索实体
     * @param vectorName 向量名称 (如 "name", "description")
     * @param queryVector 查询向量
     * @param topK 返回数量
     */
    default List<String> searchEntities(String vectorName, List<Float> queryVector, int topK) {
        // 默认实现: 忽略 vectorName, 使用单向量检索
        return searchEntities(queryVector, topK);
    }

    /**
     * 使用指定 named vector 搜索关系
     * @param vectorName 向量名称 (如 "keywords", "description")
     * @param queryVector 查询向量
     * @param topK 返回数量
     */
    default List<String[]> searchRelations(String vectorName, List<Float> queryVector, int topK) {
        // 默认实现: 忽略 vectorName, 使用单向量检索
        return searchRelations(queryVector, topK);
    }

    // ---- 预过滤支持 ----

    /**
     * 在候选名单内搜索实体 (预过滤)
     * @param candidateNames 候选实体名集合 (为空时退化为全量检索)
     */
    default List<String> searchEntities(List<Float> queryVector, int topK, Set<String> candidateNames) {
        if (candidateNames == null || candidateNames.isEmpty()) {
            return searchEntities(queryVector, topK);
        }
        // 默认实现: 先扩大检索范围再应用层过滤 (向后兼容)
        return searchEntities(queryVector, topK * 3).stream()
            .filter(candidateNames::contains)
            .limit(topK)
            .toList();
    }

    /**
     * 在候选名单内搜索实体 (预过滤 + named vector)
     * @param vectorName 向量名称
     * @param candidateNames 候选实体名集合
     */
    default List<String> searchEntities(String vectorName, List<Float> queryVector, int topK, Set<String> candidateNames) {
        if (candidateNames == null || candidateNames.isEmpty()) {
            return searchEntities(vectorName, queryVector, topK);
        }
        return searchEntities(vectorName, queryVector, topK * 3).stream()
            .filter(candidateNames::contains)
            .limit(topK)
            .toList();
    }

    /**
     * 在候选名单内搜索关系 (预过滤)
     * @param candidatePairs 候选关系 source-target 对集合 (为空时退化为全量检索)
     */
    default List<String[]> searchRelations(List<Float> queryVector, int topK, Set<String> candidatePairs) {
        if (candidatePairs == null || candidatePairs.isEmpty()) {
            return searchRelations(queryVector, topK);
        }
        // 默认实现: 先扩大检索范围再应用层过滤 (向后兼容)
        return searchRelations(queryVector, topK * 3).stream()
            .filter(pair -> candidatePairs.contains(pair[0] + "|<>|" + pair[1]))
            .limit(topK)
            .toList();
    }

    /**
     * 在候选名单内搜索关系 (预过滤 + named vector)
     * @param vectorName 向量名称
     * @param candidatePairs 候选关系 source-target 对集合
     */
    default List<String[]> searchRelations(String vectorName, List<Float> queryVector, int topK, Set<String> candidatePairs) {
        if (candidatePairs == null || candidatePairs.isEmpty()) {
            return searchRelations(vectorName, queryVector, topK);
        }
        return searchRelations(vectorName, queryVector, topK * 3).stream()
            .filter(pair -> candidatePairs.contains(pair[0] + "|<>|" + pair[1]))
            .limit(topK)
            .toList();
    }

    // ---- 段落级检索支持 ----

    /**
     * 存储段落向量
     * @param chunkId 所属 chunk 的 id
     * @param passageIndex 段落序号
     * @param text 段落文本
     * @param vector 段落向量
     */
    default void upsertPassage(String chunkId, int passageIndex, String text, List<Float> vector) {
        // 默认空实现 (向后兼容)
    }

    /**
     * 检索最相关段落
     * @return 段落检索结果列表
     */
    default List<PassageResult> searchPassages(List<Float> queryVector, int topK) {
        // 默认空实现 (向后兼容)
        return Collections.emptyList();
    }
}
