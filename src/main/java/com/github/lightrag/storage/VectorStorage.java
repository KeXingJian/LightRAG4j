package com.github.lightrag.storage;

import java.util.List;

/**
 * 向量存储接口: 实体名和关系关键词的embedding检索
 */
public interface VectorStorage {

    /**
     * 存储实体embedding
     */
    void upsertEntity(String name, List<Float> vector);

    /**
     * 存储关系embedding (用keywords的平均向量)
     */
    void upsertRelation(String source, String target, List<Float> vector);

    /**
     * 向量搜索相似实体名
     */
    List<String> searchEntities(List<Float> queryVector, int topK);

    /**
     * 向量搜索相似关系
     * @return 每对 [source, target]
     */
    List<String[]> searchRelations(List<Float> queryVector, int topK);
}
