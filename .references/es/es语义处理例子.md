以下用一个完整的端到端例子，追踪一条文档从写入到查询的全过程。

---

## 场景设定

使用 ELSER（稀疏向量）模型，对一篇关于冲浪的文章做语义搜索。

---

## 第一步：创建索引

```json
PUT /my-index
{
  "mappings": {
    "properties": {
      "title": { "type": "text" },
      "content": {
        "type": "semantic_text",
        "inference_id": ".elser-2-elasticsearch"
      }
    }
  }
}
```

此时 `content` 字段的 mapping 只有 `type` 和 `inference_id`，**没有** `model_settings` 子字段，因为还没有文档写入，ES 不知道模型的输出维度。 [1](#3-0) 

---

## 第二步：写入文档

```json
POST /my-index/_doc/1
{
  "title": "Best surfing spots",
  "content": "Hawaii has world-class surfing with warm water and consistent swells."
}
```

### 2a. `ShardBulkInferenceActionFilter` 拦截请求

请求到达协调节点后，`ShardBulkInferenceActionFilter.apply()` 检测到 `content` 字段是 `semantic_text` 类型，从集群元数据中读取 `InferenceFieldMetadata`（包含 `inference_id = .elser-2-elasticsearch`）。 [2](#3-1) 

### 2b. 提取文本，调用推理服务

`addFieldInferenceRequests` 从文档 source 中提取 `content` 字段的值 `"Hawaii has world-class surfing..."` 并构建 `FieldInferenceRequest`： [3](#3-2) 

然后调用 `inferenceProvider.service().chunkedInfer(...)` 将文本发送给 ELSER 模型： [4](#3-3) 

ELSER 返回稀疏向量结果，例如：
```
chunk[0]: offset(0, 69) → { "surfing": 3.2, "hawaii": 2.8, "water": 1.5, "waves": 1.1, ... }
```

### 2c. 将推理结果写回文档 source

`applyInferenceResponses` 将结果封装为 `SemanticTextField` 对象，然后 `appendSourceAndInferenceMetadata` 把它追加到文档 source 的 `_inference_fields` 字段中： [5](#3-4) 

此时文档 source 变为：
```json
{
  "title": "Best surfing spots",
  "content": "Hawaii has world-class surfing with warm water and consistent swells.",
  "_inference_fields": {
    "content": {
      "inference": {
        "inference_id": ".elser-2-elasticsearch",
        "model_settings": { "task_type": "sparse_embedding" },
        "chunks": {
          "content": [
            {
              "start_offset": 0,
              "end_offset": 69,
              "embeddings": { "surfing": 3.2, "hawaii": 2.8, "water": 1.5, ... }
            }
          ]
        }
      }
    }
  }
}
``` [6](#3-5) 

### 2d. `SemanticTextFieldMapper` 解析并写入 Lucene

在 shard 节点上，`SemanticTextFieldMapper` 解析 `_inference_fields.content`，将每个 chunk 写入一个 **nested 文档**： [7](#3-6) 

Lucene 中的物理结构（伪代码）：
```
父文档:
  title = "Best surfing spots"
  content = "Hawaii has world-class surfing..."

子文档 (nested, content.inference.chunks[0]):
  content.inference.chunks.embeddings (sparse_vector):
    surfing=3.2, hawaii=2.8, water=1.5, ...
  content.inference.chunks.offset:
    field="content", start=0, end=69
```

同时，mapping 被动态更新，加入 `model_settings`： [8](#3-7) 

---

## 第三步：执行语义查询

```json
GET /my-index/_search
{
  "query": {
    "semantic": {
      "field": "content",
      "query": "best places to surf as a beginner"
    }
  }
}
```

### 3a. 第一阶段 Rewrite（协调节点）：查询文本 → 向量

`SemanticQueryBuilder.doRewriteGetInferenceResults` 在协调节点上调用推理 API，将查询文本 `"best places to surf as a beginner"` 发送给 ELSER，得到查询稀疏向量： [9](#3-8) 

```
query_vector: { "surf": 2.1, "beginner": 1.8, "beach": 1.2, "learn": 0.9, ... }
```

### 3b. 第二阶段 Rewrite（数据节点）：构建 Lucene 查询

`doRewriteBuildSemanticQuery` 读取字段的 `model_settings.task_type = SPARSE_EMBEDDING`，构建： [10](#3-9) 

最终生成的 Lucene 查询结构：

```
NestedQuery(path="content.inference.chunks", scoreMode=MAX)
  └── SparseVectorQueryWrapper
        └── BooleanQuery (SHOULD)
              ├── TermQuery("content.inference.chunks.embeddings", "surf")   weight=2.1
              ├── TermQuery("content.inference.chunks.embeddings", "beginner") weight=1.8
              ├── TermQuery("content.inference.chunks.embeddings", "beach")  weight=1.2
              └── ...
``` [11](#3-10) 

### 3c. 打分逻辑

- 对文档 `_id=1` 的每个 chunk，计算查询向量与 chunk embedding 的**加权点积**
- `ScoreMode.Max` 取所有 chunk 中的**最高分**作为文档得分
- 文档 `_id=1` 的 chunk[0] 中有 `surfing=3.2`，与查询的 `surf=2.1` 匹配，得分较高

---

## 完整流程图

```mermaid
sequenceDiagram
    participant Client
    participant Filter as "ShardBulkInferenceActionFilter"
    participant ELSER as "ELSER 推理服务"
    participant Lucene

    Note over Client,Lucene: === 索引阶段 ===
    Client->>Filter: POST /my-index/_doc/1<br/>{"content": "Hawaii has world-class surfing..."}
    Filter->>Filter: 提取 content 字段文本
    Filter->>ELSER: chunkedInfer("Hawaii has world-class surfing...")
    ELSER-->>Filter: chunks[0]: {surfing:3.2, hawaii:2.8, water:1.5, ...}
    Filter->>Filter: 构建 SemanticTextField，写入 _inference_fields
    Filter->>Lucene: 继续写入（含 nested chunk 文档）
    Lucene-->>Client: 200 OK

    Note over Client,Lucene: === 查询阶段 ===
    Client->>Filter: GET /my-index/_search<br/>{"semantic": {"field":"content","query":"best places to surf"}}
    Filter->>ELSER: infer("best places to surf as a beginner")
    ELSER-->>Filter: {surf:2.1, beginner:1.8, beach:1.2, ...}
    Filter->>Lucene: NestedQuery → SparseVectorQuery (ScoreMode.Max)
    Lucene-->>Client: hits: [{_id:1, _score:X, ...}]
```

### Citations

**File:** x-pack/plugin/inference/src/yamlRestTest/resources/rest-api-spec/test/inference/10_semantic_text_field_mapping.yml (L75-83)
```yaml
"Indexes sparse vector document":
  # Checks mapping is not updated until first doc arrives
  - do:
      indices.get_mapping:
        index: test-index

  - match: { "test-index.mappings.properties.sparse_field.type": semantic_text }
  - match: { "test-index.mappings.properties.sparse_field.inference_id": sparse-inference-id }
  - length: { "test-index.mappings.properties.sparse_field": 2 }
```

**File:** x-pack/plugin/inference/src/main/java/org/elasticsearch/xpack/inference/action/filter/ShardBulkInferenceActionFilter.java (L163-177)
```java
        if (TransportShardBulkAction.ACTION_NAME.equals(action)) {
            BulkShardRequest bulkShardRequest = (BulkShardRequest) request;
            var fieldInferenceMetadata = bulkShardRequest.consumeInferenceFieldMap();
            if (fieldInferenceMetadata != null && fieldInferenceMetadata.isEmpty() == false) {
                // Maintain coordinating indexing pressure from inference until the indexing operations are complete
                IndexingPressure.Coordinating coordinatingIndexingPressure = indexingPressure.createCoordinatingOperation(false);
                Runnable onInferenceCompletion = () -> chain.proceed(
                    task,
                    action,
                    request,
                    ActionListener.releaseAfter(listener, coordinatingIndexingPressure)
                );
                processBulkShardRequest(fieldInferenceMetadata, bulkShardRequest, onInferenceCompletion, coordinatingIndexingPressure);
                return;
            }
```

**File:** x-pack/plugin/inference/src/main/java/org/elasticsearch/xpack/inference/action/filter/ShardBulkInferenceActionFilter.java (L472-482)
```java
            inferenceProvider.service()
                .chunkedInfer(
                    inferenceProvider.model(),
                    null,
                    inputs,
                    Map.of(),
                    InputType.INTERNAL_INGEST,
                    TimeValue.MAX_VALUE,
                    completionListener
                );

```

**File:** x-pack/plugin/inference/src/main/java/org/elasticsearch/xpack/inference/action/filter/ShardBulkInferenceActionFilter.java (L597-613)
```java
                    List<FieldInferenceRequest> requests = requestsMap.computeIfAbsent(inferenceId, k -> new ArrayList<>());
                    int offsetAdjustment = 0;
                    for (String v : values) {
                        if (incrementIndexingPressurePreInference(indexRequest, itemIndex) == false) {
                            return inputLength;
                        }

                        if (v.isBlank()) {
                            slot.addOrUpdateResponse(
                                new FieldInferenceResponse(field, sourceField, v, order++, 0, null, EMPTY_CHUNKED_INFERENCE)
                            );
                        } else {
                            requests.add(
                                new FieldInferenceRequest(itemIndex, field, sourceField, v, order++, offsetAdjustment, chunkingSettings)
                            );
                            inputLength += v.length();
                        }
```

**File:** x-pack/plugin/inference/src/main/java/org/elasticsearch/xpack/inference/action/filter/ShardBulkInferenceActionFilter.java (L699-744)
```java
            Map<String, Object> inferenceFieldsMap = new HashMap<>();
            for (var entry : response.responses.entrySet()) {
                var fieldName = entry.getKey();
                var responses = entry.getValue();
                Model model = null;

                InferenceFieldMetadata inferenceFieldMetadata = fieldInferenceMap.get(fieldName);
                if (inferenceFieldMetadata == null) {
                    throw new IllegalStateException("No inference field metadata for field [" + fieldName + "]");
                }

                // ensure that the order in the original field is consistent in case of multiple inputs
                Collections.sort(responses, Comparator.comparingInt(FieldInferenceResponse::inputOrder));
                Map<String, List<SemanticTextField.Chunk>> chunkMap = new LinkedHashMap<>();
                for (var resp : responses) {
                    // Get the first non-null model from the response list
                    if (model == null) {
                        model = resp.model;
                    }

                    var lst = chunkMap.computeIfAbsent(resp.sourceField, k -> new ArrayList<>());
                    var chunks = useLegacyFormat
                        ? toSemanticTextFieldChunksLegacy(resp.input, resp.chunkedResults, indexRequest.getContentType())
                        : toSemanticTextFieldChunks(resp.offsetAdjustment, resp.chunkedResults, indexRequest.getContentType());
                    lst.addAll(chunks);
                }

                List<String> inputs = useLegacyFormat
                    ? responses.stream().filter(r -> r.sourceField().equals(fieldName)).map(r -> r.input).collect(Collectors.toList())
                    : null;

                // The model can be null if we are only processing update requests that clear inference results. This is ok because we will
                // merge in the field's existing model settings on the data node.
                var result = new SemanticTextField(
                    useLegacyFormat,
                    fieldName,
                    inputs,
                    new SemanticTextField.InferenceResult(
                        inferenceFieldMetadata.getInferenceId(),
                        model != null ? new MinimalServiceSettings(model) : null,
                        ChunkingSettingsBuilder.fromMap(inferenceFieldMetadata.getChunkingSettings(), false),
                        chunkMap
                    ),
                    indexRequest.getContentType()
                );
                inferenceFieldsMap.put(fieldName, result);
```

**File:** x-pack/plugin/inference/src/main/java/org/elasticsearch/xpack/inference/action/filter/ShardBulkInferenceActionFilter.java (L793-817)
```java
    private static void appendSourceAndInferenceMetadata(
        XContentBuilder builder,
        BytesReference source,
        XContentType xContentType,
        Map<String, Object> inferenceFieldsMap
    ) throws IOException {
        builder.startObject();

        // append the original source
        try (XContentParser parser = XContentHelper.createParserNotCompressed(XContentParserConfiguration.EMPTY, source, xContentType)) {
            // skip start object
            parser.nextToken();
            while (parser.nextToken() != XContentParser.Token.END_OBJECT) {
                builder.copyCurrentStructure(parser);
            }
        }

        // add the inference metadata field
        builder.field(InferenceMetadataFieldsMapper.NAME);
        try (XContentParser parser = XContentHelper.mapToXContentParser(XContentParserConfiguration.EMPTY, inferenceFieldsMap)) {
            builder.copyCurrentStructure(parser);
        }

        builder.endObject();
    }
```

**File:** x-pack/plugin/inference/src/main/java/org/elasticsearch/xpack/inference/mapper/SemanticTextFieldMapper.java (L771-812)
```java
        var chunksField = mapper.fieldType().getChunksField();
        var embeddingsField = mapper.fieldType().getEmbeddingsField();
        var offsetsField = mapper.fieldType().getOffsetsField();
        for (var entry : field.inference().chunks().entrySet()) {
            for (var chunk : entry.getValue()) {
                var nestedContext = context.createNestedContext(chunksField);
                try (
                    XContentParser subParser = XContentHelper.createParserNotCompressed(
                        XContentParserConfiguration.EMPTY,
                        chunk.rawEmbeddings(),
                        context.parser().contentType()
                    )
                ) {
                    DocumentParserContext subContext = nestedContext.switchParser(subParser);
                    subParser.nextToken();
                    embeddingsField.parse(subContext);
                }

                if (fieldType().useLegacyFormat) {
                    continue;
                }

                try (XContentBuilder builder = XContentFactory.contentBuilder(context.parser().contentType())) {
                    builder.startObject();
                    builder.field("field", entry.getKey());
                    builder.field("start", chunk.startOffset());
                    builder.field("end", chunk.endOffset());
                    builder.endObject();
                    try (
                        XContentParser subParser = XContentHelper.createParserNotCompressed(
                            XContentParserConfiguration.EMPTY,
                            BytesReference.bytes(builder),
                            context.parser().contentType()
                        )
                    ) {
                        DocumentParserContext subContext = nestedContext.switchParser(subParser);
                        subParser.nextToken();
                        offsetsField.parse(subContext);
                    }
                }
            }
        }
```

**File:** x-pack/plugin/inference/src/main/java/org/elasticsearch/xpack/inference/mapper/SemanticTextFieldMapper.java (L1044-1101)
```java
                childQueryBuilder = switch (modelSettings.taskType()) {
                    case SPARSE_EMBEDDING -> {
                        if (inferenceResults instanceof TextExpansionResults == false) {
                            throw new IllegalArgumentException(
                                generateQueryInferenceResultsTypeMismatchMessage(inferenceResults, TextExpansionResults.NAME)
                            );
                        }

                        TextExpansionResults textExpansionResults = (TextExpansionResults) inferenceResults;
                        yield new SparseVectorQueryBuilder(
                            inferenceResultsFieldName,
                            textExpansionResults.getWeightedTokens(),
                            null,
                            null,
                            null,
                            null
                        );
                    }
                    case TEXT_EMBEDDING -> {
                        if (inferenceResults instanceof MlDenseEmbeddingResults == false) {
                            throw new IllegalArgumentException(
                                generateQueryInferenceResultsTypeMismatchMessage(inferenceResults, MlDenseEmbeddingResults.NAME)
                            );
                        }

                        MlDenseEmbeddingResults textEmbeddingResults = (MlDenseEmbeddingResults) inferenceResults;
                        float[] inference = textEmbeddingResults.getInferenceAsFloat();
                        int dimensions = modelSettings.elementType() == DenseVectorFieldMapper.ElementType.BIT
                            ? inference.length * Byte.SIZE // Bit vectors encode 8 dimensions into each byte value
                            : inference.length;
                        assert modelSettings.dimensions() != null
                            : "Model settings should have dimensions set by now for text embedding models";
                        if (dimensions != modelSettings.dimensions()) {
                            throw new IllegalArgumentException(
                                generateDimensionCountMismatchMessage(dimensions, modelSettings.dimensions())
                            );
                        }

                        Integer k = requestSize;
                        if (k != null) {
                            // Ensure that k is at least the default size so that aggregations work when size is set to 0 in the request
                            k = Math.max(k, DEFAULT_SIZE);
                        }

                        yield new KnnVectorQueryBuilder(inferenceResultsFieldName, inference, k, null, null, null, null)
                            .setAutoPrefilteringEnabled(true);
                    }
                    default -> throw new IllegalStateException(
                        "Field ["
                            + name()
                            + "] is configured to use an inference endpoint with an unsupported task type ["
                            + modelSettings.taskType()
                            + "]"
                    );
                };
            }

            return new NestedQueryBuilder(nestedFieldPath, childQueryBuilder, ScoreMode.Max).boost(boost).queryName(queryName);
```

**File:** x-pack/plugin/inference/src/main/java/org/elasticsearch/xpack/inference/mapper/SemanticTextFieldMapper.java (L1375-1401)
```java
        return switch (modelSettings.taskType()) {
            case SPARSE_EMBEDDING -> {
                SparseVectorFieldMapper.Builder sparseVectorMapperBuilder = new SparseVectorFieldMapper.Builder(
                    CHUNKED_EMBEDDINGS_FIELD,
                    indexVersionCreated,
                    false
                ).setStored(useLegacyFormat == false);

                configureSparseVectorMapperBuilder(indexVersionCreated, sparseVectorMapperBuilder, indexOptions);

                yield sparseVectorMapperBuilder;
            }
            case TEXT_EMBEDDING -> {
                DenseVectorFieldMapper.Builder denseVectorMapperBuilder = new DenseVectorFieldMapper.Builder(
                    CHUNKED_EMBEDDINGS_FIELD,
                    indexVersionCreated,
                    false,
                    experimentalFeaturesEnabled,
                    vectorsFormatProviders
                );

                configureDenseVectorMapperBuilder(indexVersionCreated, denseVectorMapperBuilder, modelSettings, indexOptions);

                yield denseVectorMapperBuilder;
            }
            default -> throw new IllegalArgumentException("Invalid task_type in model_settings [" + modelSettings.taskType().name() + "]");
        };
```

**File:** x-pack/plugin/inference/src/main/java/org/elasticsearch/xpack/inference/queries/SemanticQueryBuilder.java (L347-382)
```java
    private SemanticQueryBuilder doRewriteGetInferenceResults(QueryRewriteContext queryRewriteContext) {
        ResolvedIndices resolvedIndices = queryRewriteContext.getResolvedIndices();
        if (inferenceInfoFuture != null) {
            InferenceQueryUtils.InferenceInfo inferenceInfo = getResultFromFuture(inferenceInfoFuture);
            if (inferenceInfo == null) {
                return this;
            }

            ccsMinimizeRoundTripsFalseSupportCheck(queryRewriteContext, inferenceInfo, NAME);

            SemanticQueryBuilder rewritten = this;
            var newInferenceResultsMap = inferenceInfo.inferenceResultsMap();
            if (Objects.equals(inferenceResultsMap, newInferenceResultsMap) == false) {
                inferenceResultsErrorCheck(newInferenceResultsMap);

                // Keep a reference to the future so that we can check that the inference results map doesn't change in further rewrite
                // cycles
                rewritten = new SemanticQueryBuilder(this, newInferenceResultsMap, inferenceInfoFuture, ccsRequest);
            }
            return rewritten;
        }

        boolean ccsRequest = resolvedIndices.getRemoteClusterIndices().isEmpty() == false;
        PlainActionFuture<InferenceQueryUtils.InferenceInfo> newInferenceInfoFuture = new PlainActionFuture<>();
        InferenceQueryUtils.InferenceInfoRequest inferenceInfoRequest = new InferenceQueryUtils.InferenceInfoRequest(
            Map.of(fieldName, 1.0f),
            query,
            inferenceResultsMap,
            false,
            false,
            false
        );
        getInferenceInfo(queryRewriteContext, inferenceInfoRequest, newInferenceInfoFuture);

        return new SemanticQueryBuilder(this, inferenceResultsMap, newInferenceInfoFuture, ccsRequest);
    }
```

**File:** x-pack/plugin/inference/src/test/java/org/elasticsearch/xpack/inference/queries/SemanticQueryBuilderTests.java (L248-271)
```java
    protected void doAssertLuceneQuery(SemanticQueryBuilder queryBuilder, Query query, SearchExecutionContext context) throws IOException {
        assertThat(queryTokenCount, notNullValue());
        assertThat(query, notNullValue());
        assertThat(query, instanceOf(ESToParentBlockJoinQuery.class));

        ESToParentBlockJoinQuery nestedQuery = (ESToParentBlockJoinQuery) query;
        assertThat(nestedQuery.getScoreMode(), equalTo(ScoreMode.Max));

        switch (inferenceResultType) {
            case NONE -> assertThat(nestedQuery.getChildQuery(), instanceOf(MatchNoDocsQuery.class));
            case SPARSE_EMBEDDING -> assertSparseEmbeddingLuceneQuery(nestedQuery.getChildQuery());
            case TEXT_EMBEDDING -> assertTextEmbeddingLuceneQuery(nestedQuery.getChildQuery());
        }
    }

    private void assertSparseEmbeddingLuceneQuery(Query query) {
        Query innerQuery = assertOuterBooleanQuery(query);
        assertThat(innerQuery, instanceOf(SparseVectorQueryWrapper.class));
        var sparseQuery = (SparseVectorQueryWrapper) innerQuery;
        assertThat(sparseQuery.getTermsQuery(), instanceOf(BooleanQuery.class));

        BooleanQuery innerBooleanQuery = (BooleanQuery) sparseQuery.getTermsQuery();
        // no clauses as tokens would be pruned
        assertThat(innerBooleanQuery.clauses().size(), equalTo(0));
```
