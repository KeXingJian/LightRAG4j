# LightRAG4j 调用链路图

```mermaid
graph TB
    subgraph Controller["Controller Layer"]
        LRC[LightRAGController]
    end

    subgraph Service["Service Layer"]
        LRS[LightRAGService]
        DS[DocumentService]
        MS[MessageService]
        Minio[MinioStorageService]
        FP[FileParser]
    end

    subgraph Core["Core Layer"]
        GI[GraphIndexer]
        DLR[DualLevelRetriever]
        AG[AnswerGenerator]
        LCS[LlmCacheService]
    end

    subgraph LLM["LLM Layer"]
        LC[LlmClient]
    end

    subgraph Prompt["Prompt Layer"]
        P[Prompts]
    end

    subgraph Storage["Storage Layer"]
        NGS[Neo4jGraphStorage]
        VS[VectorStorage]
        QVS[QdrantVectorStorage]
    end

    subgraph Repository["Repository Layer"]
        DR[DocumentRepository]
        MR[MessageRepository]
    end

    %% ========== Import Flow ==========
    LRC -->|POST /import| DS
    DS -->|1| DR
    DS -->|2| Minio
    DS -->|3| FP
    DS -->|4| LRS
    LRS -->|chunkDocument| LRS
    LRS -->|index| GI

    GI -->|upsertChunk| NGS
    GI -->|graphConstruct prompt| P
    GI -->|LLM extract| LCS
    LCS -->|cache miss| LC
    LC -->|HTTP POST chat/completions| OpenAI
    GI -->|parseTupleOutput| GI
    GI -->|gleaning| LC
    GI -->|mergeGleaningResult| GI
    GI -->|storeExtractResult| GI

    GI -->|upsertEntity| NGS
    GI -->|linkChunkToEntity| NGS
    GI -->|embed entity| LC
    LC -->|HTTP POST embeddings| OpenAI
    GI -->|upsertEntity vector| QVS

    GI -->|upsertRelation| NGS
    GI -->|embed relation| LC
    GI -->|upsertRelation vector| QVS

    DS -->|5 update status| DR

    %% ========== Query Flow ==========
    LRC -->|POST /query| MS
    MS -->|saveQuestion| MR
    LRC -->|query| LRS
    LRS -->|retrieve| DLR

    DLR -->|keywordsExtract prompt| P
    DLR -->|LLM keywords| LCS
    LCS -->|cache miss| LC

    DLR -->|retrieveLocal| DLR
    DLR -->|retrieveGlobal| DLR
    DLR -->|retrieveHybrid| DLR

    DLR -->|embed query| LC
    DLR -->|searchEntities vector| QVS
    DLR -->|searchRelations vector| QVS

    DLR -->|getEntitiesByNames| NGS
    DLR -->|getRelationsByPairs| NGS
    DLR -->|queryEntitiesByKeywords| NGS
    DLR -->|queryRelationsByKeywords| NGS
    DLR -->|getNeighborEntities| NGS
    DLR -->|getNeighborRelations| NGS

    DLR -->|getChunksByIds| NGS
    DLR -->|buildResult| DLR

    LRS -->|generate| AG
    AG -->|buildContext| AG
    AG -->|answerGenerate prompt| P
    AG -->|LLM answer| LC

    LRS -->|saveAnswer| MS
    MS -->|save| MR

    %% ========== External ==========
    subgraph External["External Services"]
        OpenAI[OpenAI API]
        Neo4j[(Neo4j Database)]
        Qdrant[(Qdrant Vector DB)]
        MinIO[(MinIO Object Storage)]
    end

    NGS -->|bolt://localhost:7687| Neo4j
    QVS -->|http://localhost:6333| Qdrant
    Minio -->|S3 API| MinIO
```

## 调用流程简述

### 1. 文件导入流程 `POST /api/v1/rag/import`

```
Controller → DocumentService → MinioStorageService (存文件)
                              → FileParser (解析文档)
                              → LightRAGService.insert()
                                  → chunkDocument() (分块)
                                  → GraphIndexer.index()
                                      → Neo4jGraphStorage.upsertChunk()
                                      → LlmCacheService → LlmClient (LLM提取实体关系)
                                      → parseTupleOutput() / mergeGleaningResult()
                                      → storeExtractResult()
                                          → Neo4jGraphStorage.upsertEntity/upsertRelation
                                          → QdrantVectorStorage.upsertEntity/upsertRelation
```

### 2. 查询流程 `POST /api/v1/rag/query`

```
Controller → MessageService.saveQuestion()
           → LightRAGService.query()
               → DualLevelRetriever.retrieve()
                   → LlmCacheService → LlmClient (关键词提取)
                   → QdrantVectorStorage (向量检索)
                   → Neo4jGraphStorage (图查询 + 邻居扩展)
               → AnswerGenerator.generate()
                   → Prompts.answerGenerate()
                   → LlmClient (LLM生成回答)
           → MessageService.saveAnswer()
```
