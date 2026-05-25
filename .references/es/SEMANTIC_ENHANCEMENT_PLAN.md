# LightRAG4j 借鉴 ES 语义搜索思想的 API 增强方案

## 一、设计原则

- **零替换**：保持 Neo4j + Qdrant 现有架构不变，所有现有代码继续工作
- **纯增强**：在现有接口和链路基础上扩展新方法/新逻辑
- **可开关**：所有增强特性通过配置启用，默认关闭不影响现有行为
- **借鉴思想**：提取 ES `dense_vector` + `knn` + `semantic_text` + `RRF` 的核心设计哲学，用 Java 自研逻辑融入现有代码

---

## 二、ES 核心思想提炼与映射

| ES 特性 | 核心思想 | 本项目整合位置 | 实现方式 |
|---------|---------|---------------|----------|
| **Hybrid Search** (BM25 + kNN) | 向量语义检索与文本词法检索互补融合，不是非此即彼 | `DualLevelRetriever` | 在现有向量检索旁增加 Neo4j 全文检索路，RRF 融合 |
| **RRF** (Reciprocal Rank Fusion) | 多路召回按排名倒数融合，消除分数量纲差异 | `DualLevelRetriever.retrieveHybrid()` | 替换 RoundRobinMerge 为 RrfFusionEngine |
| **semantic_text** 自动分块 | 按语义边界分块，非固定长度截断 | `LightRAGService.chunkDocument()` | 新增 `SemanticChunker`，基于 embedding 相似度检测边界 |
| **kNN Pre-filtering** | 向量检索前先过滤候选集，减少无效计算 | `VectorStorage` 接口 + `DualLevelRetriever` | 扩展接口支持 `filter` 参数，检索前先查 Neo4j 拉候选名单 |
| **Multi-vector fields** | 一个文档多个向量视角（标题向量、内容向量） | `GraphIndexer.storeExtractResult()` | Entity 同时建 `name_vector` + `description_vector`；Relation 同时建 `keywords_vector` + `description_vector` |
| **Query Vector Builder** | 查询端直接文本向量化，不依赖手工关键词拼接 | `DualLevelRetriever` | 检索时并行发送 `keywords_vector` + `raw_query_vector` 双路向量查询 |
| **Nested inner_hits** | 返回文档内最相关的子段落，非整篇文档 | `LightRAGService.chunkDocument()` + `AnswerGenerator` | Chunk 内部再切分语义段落分别建向量，检索返回最相关段落 |

---

## 三、具体整合方案

### 3.1 混合检索增强（Hybrid Search）

#### 现状问题
当前 `DualLevelRetriever` 仅有：
1. **向量检索路**：Qdrant 纯向量相似度（语义匹配强，但无法精确匹配关键词）
2. **兜底路**：Neo4j regex（性能差，仅作 fallback）

#### 借鉴 ES 思想
ES 的 `knn` 查询可与 `query`（BM25）在同一请求中执行，按 `score = boost_query * bm25_score + boost_knn * knn_score` 融合。

#### 整合方案
**在现有 `DualLevelRetriever` 中增加 Neo4j 全文检索路：**

```java
// 新增：基于 Neo4j 全文索引的文本检索
public class Neo4jGraphStorage {
    /**
     * 全文检索实体（Neo4j 原生支持 fulltext index）
     */
    public List<Entity> searchEntitiesFulltext(String queryText, int topK) {
        try (Session session = driver.session()) {
            Result result = session.run("""
                CALL db.index.fulltext.queryNodes('entityFulltext', $query) YIELD node, score
                RETURN node, score LIMIT $limit
                """, Map.of("query", queryText, "limit", topK));
            return result.list(r -> toEntity(r.get("node").asNode()));
        }
    }
}
```

**检索时双路并行：**

```java
// DualLevelRetriever.retrieveHybrid() 改造后
private RetrieveResult retrieveHybrid(Keywords keywords) {
    // ---- 向量路（现有逻辑保留）----
    List<Entity> vectorEntities = retrieveEntitiesByVector(keywords.getLowLevel());
    List<Relation> vectorRelations = retrieveRelationsByVector(keywords.getHighLevel());
    
    // ---- 新增：文本全文检索路 ----
    String rawQuery = /* 从上下文获取原始 query */;
    List<Entity> textEntities = storage.searchEntitiesFulltext(rawQuery, TOP_K_ENTITIES);
    List<Relation> textRelations = storage.searchRelationsFulltext(rawQuery, TOP_K_RELATIONS);
    
    // ---- 新增：RRF 融合（替代 RoundRobinMerge）----
    List<Entity> mergedEntities = rrfFusion.fuseEntities(
        List.of(vectorEntities, textEntities, localEntitiesFromGraph),
        TOP_K_ENTITIES
    );
    List<Relation> mergedRelations = rrfFusion.fuseRelations(
        List.of(vectorRelations, textRelations, localRelationsFromGraph),
        TOP_K_RELATIONS
    );
    
    // ... 后续邻居扩展逻辑不变
}
```

**Neo4j 全文索引创建（初始化时执行）：**

```cypher
CALL db.index.fulltext.createNodeIndex('entityFulltext', ['Entity'], ['name', 'description'])
CALL db.index.fulltext.createNodeIndex('relationFulltext', ['RELATES_TO'], ['description'])
CALL db.index.fulltext.createNodeIndex('chunkFulltext', ['Chunk'], ['content'])
```

#### 收益
- **精确匹配 + 语义匹配互补**："布鲁克斯" 在文本路精确命中，"跑鞋技术特点" 在向量路语义命中
- **无需额外中间件**：Neo4j 原生支持 fulltext index
- **可配置权重**：通过 `lightrag.retrieval.bm25Boost` / `vectorBoost` 调节两路权重

---

### 3.2 RRF 排名融合（替代 RoundRobin）

#### 现状问题
当前 `roundRobinMergeEntities` 简单交替取 `local[0], global[0], local[1], global[1]`，**不考虑各路结果的质量差异**。

#### 借鉴 ES 思想
ES 8.x+ 支持 `rrf` retriever，公式：`score(d) = Σ 1/(k + rank_i(d))`，通过排名倒数融合消除不同检索路的分数量纲差异。

#### 整合方案
**新增 `RrfFusionEngine`（纯 Java，约 50 行）：**

```java
@Component
public class RrfFusionEngine {
    private static final int K = 60; // RRF 常数，惩罚低排名文档
    
    public <T extends Identifiable> List<T> fuse(List<List<T>> resultsFromRetrievers, int topK) {
        Map<String, Double> rrfScores = new HashMap<>();
        Map<String, T> idToItem = new HashMap<>();
        
        for (List<T> retrieverResult : resultsFromRetrievers) {
            for (int rank = 0; rank < retrieverResult.size(); rank++) {
                T item = retrieverResult.get(rank);
                String id = item.getId(); // Entity.name 或 Relation.getKey()
                rrfScores.merge(id, 1.0 / (K + rank + 1), Double::sum);
                idToItem.putIfAbsent(id, item);
            }
        }
        
        return rrfScores.entrySet().stream()
            .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
            .limit(topK)
            .map(e -> idToItem.get(e.getKey()))
            .toList();
    }
}
```

**替换现有合并逻辑：**

```java
// 改造前
List<Entity> mergedEntities = roundRobinMergeEntities(localEntities, globalEntities);

// 改造后
List<Entity> mergedEntities = rrfFusion.fuse(
    List.of(localEntities, globalEntities), 
    Math.max(localEntities.size(), globalEntities.size())
);
```

#### 收益
- ** RoundRobin 的实体/关系去重逻辑可复用**，RRF 在其基础上增加排名加权
- 某路检索质量高时（排名靠前），该路结果在融合中权重自动提升
- 三路（local vector + global vector + text BM25）融合时效果尤其明显

---

### 3.3 语义感知分块（Semantic Chunking）

#### 现状问题
`chunkDocument()` 按固定 600 字符截断，可能在句子中间断开，导致：
- Chunk 语义不连贯，LLM 提取实体/关系质量下降
- 重叠区域（overlap）固定，无法根据内容密度动态调整

#### 借鉴 ES 思想
ES `semantic_text` 字段类型自动按 token 限制分块，并在语义边界处切分。

#### 整合方案
**新增 `SemanticChunker`，嵌入 `LightRAGService`：**

```java
@Component
public class SemanticChunker {
    private final LlmClient llm;
    private static final double SEMANTIC_THRESHOLD = 0.72; // 相邻句子相似度低于此值则切分
    
    public List<Chunk> chunk(String document, int maxChunkSize, double overlapRatio) {
        String[] sentences = document.split("(?<=。)|(?<=\\.\\s)|(?<=！)|(?<=？)|(?<=\\r?\\n\\r?\\n)");
        if (sentences.length <= 1) return List.of(buildChunk(document));
        
        // 预计算所有句子的 embedding（批处理减少 LLM 调用次数）
        List<List<Float>> embeddings = batchEmbed(sentences);
        
        List<Chunk> chunks = new ArrayList<>();
        StringBuilder current = new StringBuilder(sentences[0]);
        int startIdx = 0;
        
        for (int i = 1; i < sentences.length; i++) {
            double sim = cosineSimilarity(embeddings.get(i - 1), embeddings.get(i));
            boolean overSize = current.length() + sentences[i].length() > maxChunkSize;
            boolean semanticBreak = sim < SEMANTIC_THRESHOLD && current.length() > maxChunkSize * 0.3;
            
            if (overSize || semanticBreak) {
                chunks.add(buildChunk(current.toString().trim()));
                // 重叠区域：从当前 chunk 末尾回溯 overlapRatio
                int overlapSize = (int) (current.length() * overlapRatio);
                current = new StringBuilder(current.substring(Math.max(0, current.length() - overlapSize)));
                current.append(sentences[i]);
            } else {
                current.append(sentences[i]);
            }
        }
        
        if (!current.isEmpty()) chunks.add(buildChunk(current.toString().trim()));
        return chunks;
    }
    
    private double cosineSimilarity(List<Float> a, List<Float> b) { /* ... */ }
}
```

**在 `LightRAGService` 中集成（配置开关）：**

```java
@Service
@RequiredArgsConstructor
public class LightRAGService {
    private final SemanticChunker semanticChunker; // 新增
    private final AppConfig.LightRagProperties props;
    
    List<Chunk> chunkDocument(String document) {
        if (props.getSemanticChunkingEnabled()) {
            return semanticChunker.chunk(document, props.getChunkSize(), props.getOverlapRatio());
        }
        // 原有固定字符分块逻辑保留作为 fallback
        return legacyChunkDocument(document);
    }
}
```

#### 收益
- **语义边界处切分**：chunk 内主题一致性提升，LLM 提取准确率提升
- **动态重叠**：语义紧密的段落重叠小，语义跳跃的段落重叠大（保证上下文连贯）
- **可回退**：配置关闭后完全走原有逻辑，零风险

---

### 3.4 预过滤向量检索（Pre-filtering）

#### 现状问题
Qdrant 检索时无法按业务条件过滤（如只检索 `type=Organization` 的实体），导致：
- 检索结果包含大量不相关类型的实体
- 需要在应用层过滤，浪费向量检索资源

#### 借鉴 ES 思想
ES `knn` 查询支持 `filter` 参数，在近似最近邻搜索阶段即排除不符合条件的文档，保证返回 `k` 条有效结果。

#### 整合方案
**扩展 `VectorStorage` 接口（向后兼容）：**

```java
public interface VectorStorage {
    // 现有方法保留
    void upsertEntity(String name, List<Float> vector);
    void upsertRelation(String source, String target, List<Float> vector);
    List<String> searchEntities(List<Float> queryVector, int topK);
    List<String[]> searchRelations(List<Float> queryVector, int topK);
    
    // 新增：支持预过滤的向量检索
    default List<String> searchEntities(List<Float> queryVector, int topK, Set<String> candidateNames) {
        // 默认实现：先全量检索再在应用层过滤（向后兼容）
        return searchEntities(queryVector, topK * 3).stream()
            .filter(candidateNames::contains)
            .limit(topK)
            .toList();
    }
}
```

**在 `DualLevelRetriever` 中使用预过滤：**

```java
private List<Entity> retrieveEntitiesByVector(List<String> keywords, RetrieveContext context) {
    // 步骤1：从 Neo4j 按条件拉取候选名单（预过滤）
    Set<String> candidates = storage.filterEntityCandidates(
        keywords, 
        context.getRequiredTypes(),     // 如 ["Organization", "Person"]
        context.getMinRelevanceScore()  // 最低相关度
    );
    
    if (candidates.isEmpty()) {
        // 预过滤后无候选，fallback 到全量检索
        return legacyRetrieveEntitiesByVector(keywords);
    }
    
    // 步骤2：在候选名单内做向量检索（精准且高效）
    String queryText = String.join(" ", keywords);
    List<Float> vec = llm.embed(queryText, props.getLlm().getEmbeddingModel());
    List<String> filteredNames = vectorStorage.searchEntities(vec, TOP_K_ENTITIES, candidates);
    
    return storage.getEntitiesByNames(filteredNames);
}
```

**Neo4j 预过滤查询（Cypher）：**

```cypher
// 按类型 + 关键词预过滤候选实体
MATCH (e:Entity)
WHERE e.type IN $types 
  AND (e.name =~ $keywordRegex OR e.description =~ $keywordRegex)
RETURN e.name AS name
LIMIT $limit
```

#### 收益
- **检索精度提升**：排除 80%+ 无关类型实体，向量检索聚焦于有效候选集
- **性能提升**：Qdrant 检索范围缩小，Neo4j 回查数据量减少
- **业务语义增强**：支持 "只查人物类实体"、"只查强度>3 的关系" 等业务过滤

---

### 3.5 多向量字段（Multi-vector）

#### 现状问题
当前每个 Entity 只有一个向量（`name` 的 embedding），每个 Relation 只有一个向量（`keywords` 的 embedding）。

#### 借鉴 ES 思想
ES 支持同一文档多个 `dense_vector` 字段（如 `title_vector` + `content_vector`），检索时可按字段分别检索并融合。

#### 整合方案
**扩展 GraphIndexer 索引逻辑：**

```java
private void storeExtractResult(String chunkId, ExtractResult result) {
    for (Entity e : result.entities) {
        storage.upsertEntity(e);
        storage.linkChunkToEntity(chunkId, e.getName());
        
        // 现有：name 向量
        List<Float> nameVec = llm.embed(e.getName(), props.getLlm().getEmbeddingModel());
        vectorStorage.upsertEntity(e.getName(), nameVec);
        
        // 新增：description 向量（多视角语义）
        List<Float> descVec = llm.embed(e.getDescription(), props.getLlm().getEmbeddingModel());
        vectorStorage.upsertEntityDescription(e.getName(), descVec); // 新增方法
    }
    
    for (Relation r : result.relations) {
        storage.upsertRelation(r);
        
        // 现有：keywords 向量
        String kwText = String.join(" ", r.getKeywords());
        List<Float> kwVec = llm.embed(kwText, props.getLlm().getEmbeddingModel());
        vectorStorage.upsertRelation(r.getSource(), r.getTarget(), kwVec);
        
        // 新增：description 向量
        List<Float> descVec = llm.embed(r.getDescription(), props.getLlm().getEmbeddingModel());
        vectorStorage.upsertRelationDescription(r.getSource(), r.getTarget(), descVec); // 新增方法
    }
}
```

**扩展 VectorStorage 接口：**

```java
public interface VectorStorage {
    // 现有方法...
    
    // 新增：多向量字段支持
    void upsertEntityDescription(String name, List<Float> vector);
    void upsertRelationDescription(String source, String target, List<Float> vector);
    
    List<String> searchEntitiesByDescription(List<Float> queryVector, int topK);
    List<String[]> searchRelationsByDescription(List<Float> queryVector, int topK);
}
```

**Qdrant 实现方式（同一 collection，用 payload 区分）：**

```java
// QdrantVectorStorage 中
public void upsertEntityDescription(String name, List<Float> vector) {
    ObjectNode payload = mapper.createObjectNode();
    payload.put("name", name);
    payload.put("vector_type", "description"); // 标记向量类型
    upsertPoint(ENTITY_COLLECTION, name + "_desc", vector, payload);
}

public List<String> searchEntitiesByDescription(List<Float> queryVector, int topK) {
    // 检索时 filter: vector_type == "description"
    return searchWithFilter(ENTITY_COLLECTION, queryVector, topK, "vector_type", "description", "name");
}
```

**检索时多向量融合：**

```java
// DualLevelRetriever 中
List<String> nameMatches = vectorStorage.searchEntities(queryVector, TOP_K);
List<String> descMatches = vectorStorage.searchEntitiesByDescription(queryVector, TOP_K);

// RRF 融合 name 向量检索结果 + description 向量检索结果
List<Entity> merged = rrfFusion.fuse(
    List.of(
        storage.getEntitiesByNames(nameMatches),
        storage.getEntitiesByNames(descMatches)
    ),
    TOP_K
);
```

#### 收益
- **name 向量**：擅长精确匹配实体名称（如 "布鲁克斯"）
- **description 向量**：擅长语义匹配实体描述（如 "美国跑鞋品牌"）
- **双路融合**：同一实体从名称和描述两个视角被召回，召回率提升

---

### 3.6 Query Vector Builder（查询端多向量）

#### 现状问题
检索时：提取 keywords → 拼接成文本 → embedding → 向量检索。
问题：keywords 提取可能丢失原始 query 的语义 nuances（如 "布鲁克斯跑鞋怎么样" 提取 keywords 可能只保留 "布鲁克斯 跑鞋"，丢失 "怎么样" 的询问意图）。

#### 借鉴 ES 思想
ES `knn` 查询的 `query_vector_builder` 支持直接传入 `model_text`，由 ES 自动转换为向量。同时支持多个 query vector（multi-vector search）。

#### 整合方案
**检索时并行生成多个 query vector：**

```java
public class RetrieveContext {
    private String rawQuery;           // 原始查询文本
    private List<String> keywords;     // LLM 提取的关键词
    private String queryIntent;        // 查询意图（可选，如 "评价", "历史", "技术"）
}

// DualLevelRetriever 中
public RetrieveResult retrieve(String query, String mode) {
    Keywords keywords = extractKeywords(query, mode);
    
    // 并行生成多路 query vector
    CompletableFuture<List<Float>> rawVecFuture = 
        CompletableFuture.supplyAsync(() -> llm.embed(query, embeddingModel));
    CompletableFuture<List<Float>> kwVecFuture = 
        CompletableFuture.supplyAsync(() -> llm.embed(String.join(" ", keywords.getLowLevel()), embeddingModel));
    
    List<Float> rawVec = rawVecFuture.join();
    List<Float> kwVec = kwVecFuture.join();
    
    // 双路向量并行检索
    List<String> rawMatches = vectorStorage.searchEntities(rawVec, TOP_K);
    List<String> kwMatches = vectorStorage.searchEntities(kwVec, TOP_K);
    
    // RRF 融合原始 query 向量结果 + keywords 向量结果
    List<Entity> mergedEntities = rrfFusion.fuse(
        List.of(storage.getEntitiesByNames(rawMatches), storage.getEntitiesByNames(kwMatches)),
        TOP_K
    );
    
    // ... 后续逻辑不变
}
```

#### 收益
- **原始 query 向量**：保留完整语义（包括询问意图、语气词）
- **keywords 向量**：聚焦核心概念，减少噪声
- **双路融合**：互补召回，避免 keywords 提取遗漏关键信息

---

### 3.7 段落级检索（Passage-level / Inner Hits）

#### 现状问题
Chunk 是检索和返回的最小单位。一个 Chunk 可能包含多个主题段落，但检索时只能返回整个 Chunk，导致：
- AnswerGenerator 的上下文包含大量无关文本
- 上下文预算被浪费，有效信息密度低

#### 借鉴 ES 思想
ES `nested` + `inner_hits` 允许在文档内部检索最相关的子段落，返回时精准定位到段落级别。

#### 整合方案
**Chunk 内部再分语义段落（入库时）：**

```java
// GraphIndexer.index() 改造
public void index(List<Chunk> chunks) {
    for (Chunk chunk : chunks) {
        storage.upsertChunk(chunk);
        
        // 新增：chunk 内部语义段落切分
        List<Passage> passages = semanticChunker.splitIntoPassages(chunk.getContent());
        for (int i = 0; i < passages.size(); i++) {
            Passage p = passages.get(i);
            List<Float> vec = llm.embed(p.getText(), embeddingModel);
            // 存储段落向量，关联到 chunk
            vectorStorage.upsertPassage(chunk.getId(), i, p.getText(), vec);
        }
        
        ExtractResult result = extractFromChunk(chunk);
        storeExtractResult(chunk.getId(), result);
    }
}
```

**VectorStorage 新增段落检索：**

```java
public interface VectorStorage {
    // 现有方法...
    
    // 新增：段落级向量存储与检索
    void upsertPassage(String chunkId, int passageIndex, String text, List<Float> vector);
    
    /**
     * 检索最相关段落
     * @return List of [chunkId, passageIndex, passageText, score]
     */
    List<PassageResult> searchPassages(List<Float> queryVector, int topK);
}
```

**AnswerGenerator 中使用段落级上下文：**

```java
private String buildContext(RetrieveResult result, int charBudget) {
    StringBuilder sb = new StringBuilder();
    int remaining = charBudget;
    
    // Entities / Relations 部分不变...
    
    // 新增：Sources 部分使用段落级原文
    sb.append("\n-----Sources-----\n");
    for (PassageResult pr : result.getPassages()) {
        String text = pr.getText();
        if (remaining - text.length() - 1 < 0) break;
        sb.append("[").append(pr.getChunkId()).append("] ").append(text).append("\n");
        remaining -= text.length() + 1;
    }
    
    return sb.toString();
}
```

**Qdrant 段落存储实现：**

```java
// QdrantVectorStorage
public void upsertPassage(String chunkId, int passageIndex, String text, List<Float> vector) {
    String id = chunkId + "_passage_" + passageIndex;
    ObjectNode payload = mapper.createObjectNode();
    payload.put("chunk_id", chunkId);
    payload.put("passage_index", passageIndex);
    payload.put("text", text);
    payload.put("doc_type", "passage"); // 与 entity/relation 区分
    upsertPoint(PASSAGE_COLLECTION, id, vector, payload);
}
```

#### 收益
- **上下文精准度提升**：AnswerGenerator 只接收 Chunk 内最相关的段落，而非整篇 Chunk
- **上下文预算利用率提升**：同样字符预算下，有效信息密度提高 2-3 倍
- **可溯源**：输出中标注 `[chunkId]`，便于追溯原文出处

---

## 四、配置与开关设计

```yaml
lightrag:
  semantic:
    enabled: true                    # 总开关，默认 false（保持现有行为）
    
    hybrid-search:
      enabled: true                  # 混合检索（Neo4j 全文 + Qdrant 向量）
      bm25-boost: 0.3                # 文本检索权重
      vector-boost: 0.7              # 向量检索权重
    
    rrf-fusion:
      enabled: true                  # RRF 融合替代 RoundRobin
      k: 60                          # RRF 常数
    
    semantic-chunking:
      enabled: true                  # 语义感知分块
      threshold: 0.72                # 语义边界相似度阈值
    
    pre-filtering:
      enabled: true                  # 预过滤向量检索
      candidate-limit: 500           # 预过滤候选集上限
    
    multi-vector:
      enabled: true                  # 多向量字段（name + description）
    
    query-vector-builder:
      enabled: true                  # 查询端多向量（raw + keywords）
    
    passage-level:
      enabled: true                  # 段落级检索
      max-passages-per-chunk: 5      # 每 chunk 最大段落数
```

---

## 五、代码改动点汇总

| 文件 | 改动类型 | 改动内容 |
|------|----------|----------|
| `VectorStorage.java` | 接口扩展 | 新增 `searchEntities(vec, topK, candidates)`、`upsertEntityDescription`、`upsertPassage` 等方法（default 实现保证向后兼容） |
| `QdrantVectorStorage.java` | 实现扩展 | 实现新增接口方法，使用 payload 区分多向量类型和段落 |
| `Neo4jGraphStorage.java` | 新增方法 | 新增 `searchEntitiesFulltext`、`searchRelationsFulltext`、`filterEntityCandidates` 等方法 |
| `DualLevelRetriever.java` | 逻辑改造 | 检索链路增加文本路、RRF 融合、预过滤、多 query vector 并行 |
| `LightRAGService.java` | 逻辑增强 | `chunkDocument()` 集成 SemanticChunker（配置开关） |
| `GraphIndexer.java` | 逻辑增强 | `storeExtractResult()` 增加 description 向量、段落向量索引 |
| `AnswerGenerator.java` | 逻辑增强 | `buildContext()` 支持段落级原文 |
| 新增 `RrfFusionEngine.java` | 新增组件 | RRF 排名融合引擎 |
| 新增 `SemanticChunker.java` | 新增组件 | 语义感知分块器 |

---

## 六、预期收益

| 指标 | 当前架构 | 增强后 | 提升来源 |
|------|----------|--------|----------|
| **检索召回率** | 纯向量 + regex 兜底 | 向量 + BM25 全文 + RRF 融合 | 多路互补召回 |
| **检索精度** | RoundRobin 简单交替 | RRF 排名加权融合 | 消除量纲差异，质量高的路自动加权 |
| **chunk 质量** | 固定字符截断 | 语义边界切分 | embedding 相似度感知 |
| **向量检索效率** | 全量扫描 | 预过滤后小范围扫描 | Neo4j 先拉候选名单 |
| **上下文密度** | 整篇 chunk 返回 | 最相关子段落返回 | 段落级向量索引 |
| **查询语义保留** | 仅 keywords 向量 | raw query + keywords 双向量 | 避免关键词提取信息损失 |

---

## 七、总结

本方案**不引入任何外部中间件，不替换任何现有组件**，在 LightRAG4j 现有架构（Neo4j + Qdrant）基础上，借鉴 ES 语义搜索的六大核心思想：

1. **Hybrid Search** → Neo4j 全文检索 + Qdrant 向量检索双路并行
2. **RRF Fusion** → 替换 RoundRobin 为排名倒数融合
3. **semantic_text** → 基于 embedding 相似度的语义分块
4. **Pre-filtering** → 向量检索前 Neo4j 预拉候选名单
5. **Multi-vector** → Entity/Relation 同时建 name 向量和 description 向量
6. **Query Vector Builder** → 检索时并行使用原始 query 和 keywords 生成双路向量
7. **Inner Hits** → Chunk 内部段落级向量索引与检索

所有增强均通过接口扩展 + 配置开关实现，现有代码零侵入，可渐进式启用。
