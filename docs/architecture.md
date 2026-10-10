# LightRAG4j 架构与调用链路深度分析

> 基于港大原版 [LightRAG](https://github.com/HKUDS/LightRAG) 的 Java 移植版，实现「文档 → 分块 → LLM 实体/关系提取 → 图+向量双存储 → 双层检索 → 答案生成」的完整 Graph RAG 链路。

---

## 1. 整体架构总览

```mermaid
flowchart LR
    subgraph Client["客户端"]
        HTTP[HTTP 请求]
    end

    subgraph Web["Web 层 (8081)"]
        Ctrl["LightRAGController<br/>/api/v1/rag/*"]
        GHE["GlobalExceptionHandler<br/>@RestControllerAdvice"]
    end

    subgraph Service["Service 层"]
        DocSvc["DocumentService<br/>文档生命周期"]
        MsgSvc["MessageService<br/>问答持久化"]
        MinioSvc["MinioStorageService<br/>对象存储"]
        RagSvc["LightRAGService<br/>RAG 编排"]
        FP["FileParser<br/>.txt/.md/.doc"]
    end

    subgraph Core["Core 核心层"]
        Chunker["SemanticChunker<br/>语义分块/段落切分"]
        Indexer["GraphIndexer<br/>LLM 提取 + 索引"]
        Retriever["DualLevelRetriever<br/>local/global/hybrid"]
        Answerer["AnswerGenerator<br/>上下文构建+生成"]
        RRF["RrfFusionEngine<br/>RRF 排名融合"]
    end

    subgraph LLM["LLM 层 (OpenAI 兼容)"]
        Client["LlmClient<br/>complete / embed<br/>重试3次/超时5min"]
        Prompts["Prompts<br/>4 套提示模板"]
    end

    subgraph Storage["存储层"]
        Neo4j["Neo4jGraphStorage<br/>图存储 + 全文索引"]
        Qdrant["QdrantVectorStorage<br/>3集合多向量"]
        PG[("PostgreSQL<br/>documents/messages")]
        MinIO[("MinIO<br/>原始文档")]
    end

    HTTP --> Ctrl
    Ctrl --> GHE
    Ctrl --> DocSvc
    Ctrl --> MsgSvc
    Ctrl --> MinioSvc
    DocSvc --> MinioSvc
    DocSvc --> FP
    DocSvc --> RagSvc
    RagSvc --> Chunker
    RagSvc --> Indexer
    RagSvc --> Retriever
    RagSvc --> Answerer
    Indexer --> Client
    Indexer --> Neo4j
    Indexer --> Qdrant
    Retriever --> Client
    Retriever --> Neo4j
    Retriever --> Qdrant
    Retriever --> RRF
    Answerer --> Client
    Client --> Prompts
    MinioSvc --> MinIO
    DocSvc --> PG
    MsgSvc --> PG
```

---

## 2. 包结构与类职责

```
com.github.lightrag
├── LightRag4jApplication.java      # Spring Boot 启动入口
├── controller/
│   ├── LightRAGController.java     # REST 入口（import/query/messages/list/doc/delete）
│   └── GlobalExceptionHandler.java # 全局异常 → R.fail(500)
├── service/
│   ├── LightRAGService.java        # RAG 编排：insert / query / chunkDocument
│   ├── DocumentService.java        # 上传→MinIO→解析→索引→状态流转
│   ├── MessageService.java         # 问答记录 CRUD
│   ├── MinioStorageService.java    # MinIO 增删查
│   └── FileParser.java             # .txt/.md/.doc 解析（POI HWPF）
├── core/
│   ├── GraphIndexer.java           # 逐 chunk：LLM 提取 + Gleaning + 双存储写入
│   ├── DualLevelRetriever.java     # 3 模式检索 + 向量预过滤 + RRF 融合
│   ├── AnswerGenerator.java        # 按 token 预算构建上下文 → LLM 回答
│   ├── RrfFusionEngine.java        # score(d)=Σ 1/(K+rank)
│   └── SemanticChunker.java        # 句子 embedding 相似度语义分块
├── llm/LlmClient.java              # OpenAI 兼容 chat/embeddings 客户端
├── storage/
│   ├── Neo4jGraphStorage.java      # MERGE upsert + 全文检索 + 邻居扩展
│   ├── QdrantVectorStorage.java    # REST API，named vectors
│   └── VectorStorage.java          # 向量存储接口（default 兼容方法）
├── prompt/Prompts.java             # 提示模板 + Tuple 分隔符常量
├── model/                          # R/Entity/Relation/Chunk/Keywords/
│                                   # RetrieveResult/PassageResult/Document/Message/CacheEntry
├── config/AppConfig.java           # Neo4j driver/Qdrant/LlmClient/Semaphore/MinioClient Bean
├── repository/                     # DocumentRepository / MessageRepository (JPA)
└── utils/LightRAGUtils.java        # buildChunk / cosineSimilarity / containsChinese
```

---

## 3. 配置项速查（application.yml）

| 配置 | 值 | 作用 |
|---|---|---|
| `server.port` | 8081 | 应用端口 |
| `spring.threads.virtual.enabled` | true | 全局虚拟线程 |
| `spring.datasource` | postgresql://localhost:5432/lightrag | 元数据存储 |
| `minio.*` | localhost:9000 / bucket=lightrag-docs | 原始文件存储 |
| `lightrag.neo4j.*` | bolt://localhost:7687 | 图存储 |
| `lightrag.qdrant.*` | localhost:6333 / **dimension=1024** | 向量存储 |
| `lightrag.llm.base-url` | https://api.siliconflow.cn/v1 | LLM 网关 |
| `lightrag.llm.model` | deepseek-ai/DeepSeek-V4-Flash | 生成模型 |
| `lightrag.llm.embedding-model` | Qwen/Qwen3-Embedding-8B | 嵌入模型 |
| `lightrag.llm.chunk-size` / `overlap-ratio` | 1200 / 0.2 | 分块参数 |
| `lightrag.llm.max-context-tokens` | 28000 | 上下文预算 |
| `lightrag.llm.extract.max-input-tokens` | 24000 | Gleaning 触发上限 |
| `lightrag.concurrency.doc-parallelism` | 5 | 并发导入信号量 |
| `lightrag.semantic.rrf-fusion.k` | 60 | RRF 常数 |
| `lightrag.semantic.semantic-chunking.threshold` | 0.72 | 语义断裂阈值 |
| `lightrag.semantic.pre-filtering.candidate-limit` | 500 | 向量检索预过滤上限 |
| `lightrag.semantic.passage-level.*` | 5 / 10 | 段落检索参数 |

> 注：`hybrid-search.bm25-boost` / `vector-boost` 仅存在于配置属性中，代码未实际使用。

---

## 4. 数据模型与存储设计

### 4.1 存储层对应关系

```mermaid
flowchart TB
    subgraph Neo4j["Neo4j (图)"]
        E["(:Entity {name, type, description, sourceChunkIds})"]
        R["[:RELATES_TO {target, description, keywords, strength, sourceChunkIds}]"]
        C["(:Chunk {id, text, sourceFile})"]
        E ---|"MERGE (s)-[r]->(t)"| E
        E ---|"linkChunkToEntity"| C
    end

    subgraph Qdrant["Qdrant (向量, dim=1024, Cosine)"]
        QE["lightrag_entities<br/>id=entityName<br/>向量: name + description"]
        QR["lightrag_relations<br/>id='source|<>|target'<br/>向量: keywords + description"]
        QP["lightrag_passages<br/>id='chunkId_passageIndex'<br/>向量: text"]
    end

    subgraph PG["PostgreSQL (JPA/Flyway)"]
        D["documents (id, fileName, status, ...)"]
        M["messages (id, query, answer, mode, ...)"]
    end

    subgraph MinIO["MinIO"]
        OBJ["原始文件 object"]
    end
```

### 4.2 实体关系要点

- **实体去重**：`MERGE` 按 name；`ON MATCH` 时 description 追加拼接、`apoc.coll.toSet` 合并 sourceChunkIds（依赖 APOC 插件）
- **关系去重**：`MERGE (s)-[r:RELATES_TO {target}]->(t)`，strength 取最大值，keywords 去重合并
- **关系方向**：视为无向（LLM 可能反置 source/target，检索时用 pair 双向匹配）
- **Qdrant 集合懒初始化**：dim 由首次 embedding 决定，改 embedding 模型需删集合重建

---

## 5. 核心调用链路

### 5.1 导入链路（文档 → 图谱索引）

```mermaid
sequenceDiagram
    autonumber
    actor U as 用户
    participant C as LightRAGController
    participant DS as DocumentService
    participant MIN as MinioStorageService
    participant FP as FileParser
    participant RS as LightRAGService
    participant SC as SemanticChunker
    participant GI as GraphIndexer
    participant LLM as LlmClient
    participant NG as Neo4jGraphStorage
    participant QS as QdrantVectorStorage

    U->>C: POST /api/v1/rag/import (multipart files[])
    C->>C: 预读 bytes 到内存 (FileTask)
    C->>C: CompletableFuture.runAsync +<br/>newVirtualThreadPerTaskExecutor
    C->>C: docSemaphore.acquire() (限流5)

    C->>DS: uploadAndIndex(name, contentType, bytes, size)
    DS->>DS: ① PG 保存 Document(status=UPLOADED)
    DS->>MIN: upload(objectName, bytes)
    DS->>DS: ② status=PROCESSING
    DS->>FP: parse(bytes, filename)
    FP-->>DS: String content (.txt/.md/.doc)
    DS->>RS: insert(content)

    RS->>SC: chunk(content, 1200, 0.2)
    Note over SC: 按句子切分<br/>逐句 llm.embed 预计算<br/>长度+余弦相似度<0.72 判定语义边界<br/>重叠回溯 overlapRatio*maxSize
    SC-->>RS: List<Chunk>

    RS->>GI: index(chunks)  [顺序逐块]
    loop 每个 chunk
        GI->>NG: upsertChunk(chunk)
        GI->>GI: containsChinese → 语言检测
        GI->>LLM: complete(graphConstruct)  # 首次提取
        GI->>GI: parseTupleOutput(<|#|> Tuple)
        opt 估算 token ≤ 24000
            GI->>LLM: complete(entityContinueExtraction)  # Gleaning 增量
            GI->>GI: mergeGleaningResult (实体按名/关系按pair去重)
        end
        loop 每个实体
            GI->>NG: upsertEntity + linkChunkToEntity
            GI->>LLM: embed(name) / embed(description)
            GI->>QS: upsertEntityVectors (双向量)
        end
        loop 每个关系
            GI->>NG: upsertRelation
            GI->>LLM: embed(keywords) / embed(description)
            GI->>QS: upsertRelationVectors (双向量)
        end
        GI->>SC: splitIntoPassages(chunk, max=5)
        loop 每个段落
            GI->>LLM: embed(text)
            GI->>QS: upsertPassage
        end
    end

    DS->>DS: ③ status=INDEXED, processedAt
    C-->>U: R.ok("已提交导入任务，共N个文件正在后台处理")
```

**关键细节：**

- **分块（SemanticChunker.chunk）**：按 `。/. /！/？/空行` 切句子 → 串行预计算全部句子 embedding → 累积直到「超长 1200」或「语义断裂（相似度<0.72 且长度>360）」触发切块 → 从块尾回溯 `1200*0.2=240` 字符作为下块开头
- **Tuple 解析（parseTupleOutput）**：`entity<|#|>name<|#|>type<|#|>desc`（4字段）/ `relation<|#|>src<|#|>tgt<|#|>kw<|#|>desc`（5字段），自动修复 LLM 分隔符损坏（13 种模式）
- **Gleaning 增量提取**：二次 LLM 调用补漏实体/关系并修正格式，再按 name / sorted(source,target) 去重（描述长者优先）
- **索引为顺序执行**：chunk 之间无并行，单 chunk 内实体/关系循环串行调用 LLM embed（成本大头）

### 5.2 查询链路（检索 → 生成）

```mermaid
sequenceDiagram
    autonumber
    actor U as 用户
    participant C as LightRAGController
    participant MS as MessageService
    participant RS as LightRAGService
    participant DR as DualLevelRetriever
    participant LLM as LlmClient
    participant NG as Neo4jGraphStorage
    participant QS as QdrantVectorStorage
    participant RRF as RrfFusionEngine
    participant AG as AnswerGenerator

    U->>C: POST /api/v1/rag/query {"query","mode"(默认hybrid)}
    C->>MS: saveQuestion(query, mode)
    C->>RS: query(query, mode)
    RS->>DR: retrieve(query, mode)

    DR->>LLM: complete(keywordsExtract)
    DR->>DR: 解析 high<|#|>kw / low<|#|>kw
    Note over DR: 失败降级: low=[原query], high=[]

    alt mode = local
        DR->>DR: retrieveEntitiesByVector (ll_keywords)
        DR->>NG: getNeighborRelations + getNeighborEntities
    else mode = global
        DR->>DR: retrieveRelationsByVector (hl_keywords)
        DR->>NG: getEntitiesByNames + 邻居扩展
    else mode = hybrid (默认)
        DR->>DR: local 路径: 实体向量检索 → 关系扩展
        DR->>DR: global 路径: 关系向量检索 → 实体扩展
        DR->>NG: 全文检索 (实体/关系/Chunk)
        DR->>LLM: embed(rawQuery)
        DR->>QS: searchPassages (topK=10)
        DR->>RRF: fuseEntities(≤3路) / fuseRelations(≤3路)
    end

    DR->>NG: getChunksByIds (聚合 sourceChunkIds)
    DR-->>RS: RetrieveResult{entities, relations, chunks, passages}
    RS->>AG: generate(query, result)
    AG->>AG: 预算: 28000*0.75*1.5 ≈ 31500 字符
    AG->>AG: buildContext: Entities→Relations→Sources (截断)
    AG->>LLM: complete(answerGenerate)
    AG-->>RS: answer
    RS-->>C: answer
    C->>MS: saveAnswer(msgId, answer)
    C-->>U: R.ok(answer)
```

### 5.3 向量检索子链路（Hybrid 的核心：预过滤 + 双向量 + RRF）

```mermaid
flowchart TD
    A["extractKeywords"] --> B["filterEntityCandidates<br/>Neo4j 正则预过滤 ≤500 候选名"]
    B --> C["并行 embed<br/>rawQuery || lowKeywords"]
    C --> D["4 路向量检索<br/>name向量×2 + description向量×2<br/>(Qdrant payload 候选过滤)"]
    D --> E["RRF fuse → Top10 实体"]
    E --> F["向量为空?"]
    F -->|"是"| G["Neo4j 正则 queryEntitiesByKeywords 兜底"]
    F -->|"否"| H["getNeighborRelations 扩展"]
    G --> H
    H --> I["getChunksByIds 聚合原文"]

    style C fill:#ffd,stroke:#aa0
    style E fill:#dff,stroke:#0aa
```

- **候选预过滤**：先拿 low-level 关键词在 Neo4j 用正则找出候选实体名集合（≤500），向量搜索时作为 Qdrant payload filter（`match.any`），避免全库向量扫描
- **关系候选过滤**：Qdrant 侧用 `should` 数组，每组 `must` 精确匹配 source+target（关系 id=`source|<>|target` 由 filterRelationCandidates 返回同格式）
- **并行向量化**：`CompletableFuture.supplyAsync` 并行 embed rawQuery 与 keywords（ForkJoinPool 公共池）
- **降级链**：向量检索异常 → legacy 单向量 → 正则兜底 → 空列表

### 5.4 答案生成子链路

```mermaid
flowchart LR
    A["RetrieveResult"] --> B{"优先级填充<br/>Entities → Relationships → Sources"}
    B --> C["预算 31500 字符"]
    C -->|"Entities 超限"| D["截断实体列表"]
    C -->|"Relationships 超限"| E["截断关系列表"]
    C -->|"Sources 优先"| F["PassageResult 段落原文<br/>不足补整 Chunk"]
    D --> G["拼接上下文"]
    E --> G
    F --> G
    G --> H["Prompts.answerGenerate(query, context)"]
    H --> I["预估 token 超限?"]
    I -->|"是"| J["二次截断 context"]
    I -->|"否"| K["llm.complete → 答案"]
    J --> K
```

---

## 6. 详细类级方法清单

### 6.1 LightRAGService（编排门面）

| 方法 | 行号 | 说明 |
|---|---|---|
| `insert(String document)` | L28 | 分块 → 索引，核心入口 |
| `query(String query, String mode)` | L35 | 检索 → 生成答案 |
| `chunkDocument(String)` | L43 | 包私有，调 SemanticChunker |

### 6.2 GraphIndexer（索引核心，456 行）

| 方法 | 行号 | 说明 |
|---|---|---|
| `index(List<Chunk>)` | L43 | 顺序逐块索引 |
| `extractFromChunk(Chunk)` | L64 | 语言检测 → 首次提取 → Gleaning → 合并 |
| `mergeGleaningResult` | L111 | 实体按 name、关系按 pair 去重 |
| `parseTupleOutput(String, String)` | L153 | `<|#|>` Tuple 解析 + 损坏修复(13种) |
| `storeExtractResult` | L379 | 实体/关系双向量 upsert + 段落向量 upsert |

### 6.3 DualLevelRetriever（检索核心，440 行）

| 方法 | 行号 | 说明 |
|---|---|---|
| `retrieve(query, mode)` | L53 | 关键词提取 + 模式分发 |
| `retrieveLocal` | L74 | 实体优先 + 邻居扩展 |
| `retrieveGlobal` | L106 | 关系优先 + 邻居扩展 |
| `retrieveHybrid` | L148 | 四路召回 + RRF 融合（邻居扩展已注释） |
| `retrieveEntitiesByVector` | L265 | 预过滤 + 并行 embed + 4 路搜索 + RRF |
| `retrieveRelationsByVector` | L326 | 同上，关系版 |
| `extractKeywords(query)` | L392 | high/low 关键词提取，失败降级 |

### 6.4 Neo4jGraphStorage（图存储，411 行）

| 方法 | 说明 |
|---|---|
| `initSchema` | 唯一约束 + 3 全文索引（entity/relation/chunk） |
| `upsertEntity` | MERGE + description 追加 + sourceChunkIds 去重合并 |
| `upsertRelation` | MERGE + strength 取 max + keywords 去重 |
| `search*Fulltext` | `db.index.fulltext.query*` 全文检索 |
| `getNeighborEntities/Relations` | 一跳邻居，排除已命中实体 |
| `filterEntityCandidates/filterRelationCandidates` | 正则预过滤候选（≤500） |
| `queryEntitiesByKeywords` | 正则兜底 |

### 6.5 QdrantVectorStorage（向量存储，460 行）

| 方法 | 说明 |
|---|---|
| `upsertEntityVectors` | 集合 `lightrag_entities`，name/description 双向量 |
| `upsertRelationVectors` | 集合 `lightrag_relations`，id=`source\|<>\|target` |
| `upsertPassage` | 集合 `lightrag_passages`，id=`chunkId_idx` |
| `searchEntities` | 带候选过滤 `match.any` |
| `searchRelations` | 带候选过滤 `should`+`must` 精确 pair |
| `searchPassages` | 段落级检索 → PassageResult |

### 6.6 LlmClient（LLM 客户端，171 行）

- `complete(prompt)`：`{baseUrl}/chat/completions`，`temperature=0.0`、`max_tokens=8192`，重试 3 次（`sleep(3000*attempt)`），超时 5 分钟
- `embed(text)`：`{baseUrl}/embeddings`，重试 3 次（`sleep(2000*attempt)`）
- 兼容 `choices[0].message.content` 与 `choices[0].text` 两种响应

### 6.7 REST API 端点

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/api/v1/rag/import` | multipart files[]，**异步**后台导入 |
| POST | `/api/v1/rag/query` | `{query, mode}`，同步返回答案 |
| GET | `/api/v1/rag/messages` | 问答历史 |
| GET | `/api/v1/rag/list` | 文档列表 |
| GET | `/api/v1/rag/doc/{id}` | MinIO 下载（inline） |
| DELETE | `/api/v1/rag/{id}` | 删除 MinIO 对象 + PG 记录 |

> 注：`/api/v1/rag/retrieve` 端点不存在（AGENTS.md 已过时）；import 不接受 chunkSize/overlapRatio 参数，均从配置读取。

---

## 7. 并发与性能特征

| 位置 | 并发策略 | 说明 |
|---|---|---|
| `/import` | `CompletableFuture.runAsync` + 每文件虚拟线程 + `Semaphore(5)` | 文档级并行，受 `doc-parallelism` 限流 |
| `SemanticChunker` | **串行** | 逐句 embed，注释明确「串行耗时」 |
| `GraphIndexer.index` | **顺序** | chunk 逐个处理，实体/关系/段落串行 |
| 向量检索 | `CompletableFuture.supplyAsync` ×2 | rawQuery 与 keywords 并行 embed（公共 ForkJoinPool） |
| Spring 虚拟线程 | 全局开启 | `spring.threads.virtual.enabled=true`，Tomcat max=200 |

---

## 8. 容错与降级策略

```mermaid
flowchart TD
    A["关键词提取失败"] --> A1["lowLevel=[原query]"]
    B["实体向量检索异常"] --> B1["legacy 单向量检索"]
    B1 -->|"再失败"| B2["Neo4j 正则兜底"]
    C["关系向量检索异常"] --> C1["legacy 单向量检索"]
    C1 -->|"再失败"| C2["Neo4j 正则兜底"]
    D["段落向量检索异常"] --> D1["passages=空"]
    E["未知 mode"] --> E1["回退 hybrid"]
    F["Qdrant 异常"] --> F1["仅 log.error 静默降级"]
    G["LLM 输出非 JSON/Tuple 损坏"] --> G1["13 种模式修复 + 字段过滤"]
```

---

## 9. 已知边界与注意事项

1. **实体名不一致**：MERGE 依赖 name 精确匹配，LLM 可能输出「布鲁克斯」vs「Brooks」导致重复实体
2. **关系无向性**：LLM 反转 source/target 不影响存储（target 属性固定），但检索时以 pair 双向匹配兜底
3. **Gleaning 触发**：prompt 长度/2 估算 token，超过 `max-input-tokens=24000` 跳过二次提取
4. **APOC 强依赖**：`apoc.coll.toSet` 必须安装 APOC 插件
5. **Qdrant 集合维度锁定**：dim 由首次 embedding 决定（配置 1024），换模型需删集合
6. **中文判定启发式**：`containsChinese` 对混合语言可能误判，影响提示模板语言
7. **Hybrid 邻居扩展被注释**：`retrieveHybrid` 中 getNeighborEntities/getNeighborRelations 已注释，跨子图跳转能力减弱
8. **配置冗余**：bm25/vector boost 未接入代码
