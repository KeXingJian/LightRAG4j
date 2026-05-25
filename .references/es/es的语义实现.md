ES 的语义搜索实现分为**索引阶段**和**查询阶段**两个核心流程，以下逐层详细说明。

---

## 一、索引阶段：文本 → 向量 → 存储

### 1. 拦截 Bulk 请求，触发推理

`ShardBulkInferenceActionFilter` 是整个流程的入口。它作为 `MappedActionFilter` 注册，在 `TransportShardBulkAction` 执行前拦截所有 bulk 写入请求： [1](#2-0) 

当 bulk 请求中包含 `semantic_text` 字段时，过滤器会：
1. 从集群元数据中读取字段的 `InferenceFieldMetadata`（包含 `inference_id`、`chunking_settings` 等）
2. 提取文档中对应字段的原始文本
3. 批量调用推理服务生成 embedding [2](#2-1) 

批量大小由 `indices.inference.batch_size` 控制（默认 1MB），超过阈值则分批处理： [3](#2-2) 

### 2. 文本分块（Chunking）

`EmbeddingRequestChunker` 负责将长文本切分为多个 chunk，每个 chunk 记录其在原始文本中的字符偏移量（`start_offset`/`end_offset`）： [4](#2-3) 

支持的分块策略（通过 `chunking_settings` 配置）：
- `sentence`（默认）：按句子分割
- `word`：按词数分割，支持 `overlap`
- `none`：不分块，整段文本作为一个 chunk

### 3. 将推理结果写回文档 source

推理完成后，`ShardBulkInferenceActionFilter` 将 embedding 结果以 `_inference_fields` 元数据字段的形式追加到文档 source 中： [5](#2-4) 

### 4. 映射层解析并写入 Lucene

`SemanticTextFieldMapper.parseCreateFieldFromContext` 解析上述结构，将每个 chunk 的 embedding 写入 Lucene nested 文档： [6](#2-5) 

### 5. 存储结构

`SemanticTextField` 定义了完整的存储格式： [7](#2-6) 

最终在 Lucene 中的物理结构为：

```
{field_name}.inference.chunks[]          ← nested 文档
  ├── .embeddings                         ← dense_vector 或 sparse_vector
  └── .offset (start, end, field)         ← 字符偏移量（新格式）
```

embedding 字段类型由模型的 `task_type` 决定： [8](#2-7) 

---

## 二、查询阶段：查询文本 → 向量 → 相似度搜索

### 1. 查询拦截与重写

`InferencePlugin` 注册了三个 `QueryRewriteInterceptor`，透明地将普通查询转换为语义查询： [9](#2-8) 

- `SemanticMatchQueryRewriteInterceptor`：当 `match` 查询的目标字段是 `semantic_text` 时，自动转换为 `SemanticQueryBuilder`
- `SemanticKnnVectorQueryRewriteInterceptor`：拦截 `knn` 查询
- `SemanticSparseVectorQueryRewriteInterceptor`：拦截 `sparse_vector` 查询

### 2. SemanticQueryBuilder 的两阶段 Rewrite

`SemanticQueryBuilder.doRewrite` 分两个阶段执行： [10](#2-9) 

**第一阶段（协调节点）**：调用推理服务，将查询文本转换为向量，存入 `inferenceResultsMap`： [11](#2-10) 

**第二阶段（数据节点）**：根据字段的 `SemanticTextFieldType` 和推理结果，构建最终的 Lucene 查询： [12](#2-11) 

### 3. 最终 Lucene 查询结构

最终生成的是一个 `ESToParentBlockJoinQuery`（nested query），对每个 chunk 进行向量相似度搜索，取最高分的 chunk 作为文档得分（`ScoreMode.Max`）： [13](#2-12) 

- **Dense vector（text_embedding）**：生成 `KnnFloatVectorQuery` 或 `KnnByteVectorQuery`（HNSW 近似最近邻）
- **Sparse vector（ELSER）**：生成 `SparseVectorQueryWrapper`（加权 token 点积）

---

## 三、完整流程图

```mermaid
sequenceDiagram
    participant Client
    participant BulkFilter as "ShardBulkInferenceActionFilter"
    participant InferenceService as "InferenceService"
    participant Lucene

    Client->>BulkFilter: POST /_bulk (含 semantic_text 字段)
    BulkFilter->>BulkFilter: 提取原始文本 + 读取 InferenceFieldMetadata
    BulkFilter->>InferenceService: chunkedInfer(texts, chunkingSettings)
    InferenceService-->>BulkFilter: ChunkedInference (chunks + embeddings)
    BulkFilter->>BulkFilter: 将结果写入 _inference_fields
    BulkFilter->>Lucene: 继续 bulk 写入
    Lucene->>Lucene: SemanticTextFieldMapper 解析 chunks，写入 nested 文档

    Client->>BulkFilter: GET /_search (match/semantic query)
    Note over BulkFilter: QueryRewriteInterceptor 拦截
    BulkFilter->>InferenceService: infer(queryText) → 查询向量
    InferenceService-->>BulkFilter: InferenceResults
    BulkFilter->>Lucene: ESToParentBlockJoinQuery (KnnVectorQuery / SparseVectorQuery)
    Lucene-->>Client: 按 chunk 最高相似度打分的文档列表
```

---

## 四、关键设计要点

| 设计点 | 说明 |
|---|---|
| **推理时机** | 索引时在协调节点完成，不在 shard 节点执行，避免重复推理 |
| **分块存储** | 每个 chunk 作为独立 nested 文档，查询时取最高分 chunk 代表文档 |
| **动态映射** | 首次索引时根据模型的 `task_type` 动态创建 `dense_vector` 或 `sparse_vector` 子字段 |
| **双端点** | `inference_id`（索引时）和 `search_inference_id`（查询时）可分离，支持不同模型 |
| **透明拦截** | `match` 查询自动被拦截转换，用户无需感知底层向量类型 |
| **BBQ 量化** | 新索引的 dense vector 默认使用 `bbq_hnsw` 量化，节省存储空间 | [14](#2-13)

### Citations

**File:** x-pack/plugin/inference/src/main/java/org/elasticsearch/xpack/inference/action/filter/ShardBulkInferenceActionFilter.java (L90-99)
```java
/**
 * A {@link MappedActionFilter} that intercepts {@link BulkShardRequest} to apply inference on fields specified
 * as {@link SemanticTextFieldMapper} in the index mapping. For each semantic text field referencing fields in
 * the request source, we generate embeddings and include the results in the source under the semantic text field
 * name as a {@link SemanticTextField}.
 * This transformation happens on the bulk coordinator node, and the {@link SemanticTextFieldMapper} parses the
 * results during indexing on the shard.
 *
 */
public class ShardBulkInferenceActionFilter implements MappedActionFilter {
```

**File:** x-pack/plugin/inference/src/main/java/org/elasticsearch/xpack/inference/action/filter/ShardBulkInferenceActionFilter.java (L156-180)
```java
    public <Request extends ActionRequest, Response extends ActionResponse> void apply(
        Task task,
        String action,
        Request request,
        ActionListener<Response> listener,
        ActionFilterChain<Request, Response> chain
    ) {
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
        }
        chain.proceed(task, action, request, listener);
    }
```

**File:** x-pack/plugin/inference/src/main/java/org/elasticsearch/xpack/inference/action/filter/ShardBulkInferenceActionFilter.java (L287-329)
```java
        private void executeNext(int itemOffset) {
            if (itemOffset >= bulkShardRequest.items().length) {
                onCompletion.run();
                return;
            }

            var items = bulkShardRequest.items();
            Map<String, List<FieldInferenceRequest>> fieldRequestsMap = new HashMap<>();
            long totalInputLength = 0;
            int itemIndex = itemOffset;
            while (itemIndex < items.length && totalInputLength < batchSizeInBytes) {
                var item = items[itemIndex];
                totalInputLength += addFieldInferenceRequests(item, itemIndex, fieldRequestsMap);
                itemIndex += 1;
            }
            int nextItemOffset = itemIndex;
            Runnable onInferenceCompletion = () -> {
                try {
                    for (int i = itemOffset; i < nextItemOffset; i++) {
                        var result = inferenceResults.get(i);
                        if (result == null) {
                            continue;
                        }
                        var item = items[i];
                        try {
                            applyInferenceResponses(item, result);
                        } catch (Exception exc) {
                            item.abort(bulkShardRequest.index(), exc);
                        }
                        // we don't need to keep the inference results around
                        inferenceResults.set(i, null);
                    }
                } finally {
                    executeNext(nextItemOffset);
                }
            };

            try (var releaseOnFinish = new RefCountingRunnable(onInferenceCompletion)) {
                for (var entry : fieldRequestsMap.entrySet()) {
                    executeChunkedInferenceAsync(entry.getKey(), null, entry.getValue(), releaseOnFinish.acquire());
                }
            }
        }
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

**File:** x-pack/plugin/core/src/main/java/org/elasticsearch/xpack/core/inference/chunking/EmbeddingRequestChunker.java (L36-72)
```java
/**
 * This class creates optimally sized batches of input strings
 * for batched processing splitting long strings into smaller
 * chunks. Multiple inputs may be fit into a single batch or
 * a single large input that has been chunked may spread over
 * multiple batches.
 * <p>
 * The final aspect is to gather the responses from the batch
 * processing and map the results back to the original element
 * in the input list.
 */
public class EmbeddingRequestChunker<E extends EmbeddingResults.Embedding<E>> {

    // Visible for testing
    record Request(int inputIndex, int chunkIndex, ChunkOffset chunk, InferenceString input) {
        public InferenceString chunkText() {
            if (chunk.start() == 0 && chunk.end() == input.value().length()) {
                return input;
            } else {
                return new InferenceString(input.dataType(), input.dataFormat(), input.value().substring(chunk.start(), chunk.end()));
            }
        }
    }

    public record BatchRequest(List<Request> requests) {
        public Supplier<List<InferenceStringGroup>> inputs() {
            return () -> requests.stream().map(request -> new InferenceStringGroup(request.chunkText())).collect(Collectors.toList());
        }
    }

    public record BatchRequestAndListener(BatchRequest batch, ActionListener<InferenceServiceResults> listener) {}

    // The maximum number of chunks that are stored for any input text.
    // If the configured chunker chunks the text into more chunks, each
    // chunk is sent to the inference service separately, but the results
    // are merged so that only this maximum number of chunks is stored.
    private static final int MAX_CHUNKS = 512;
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

**File:** x-pack/plugin/inference/src/main/java/org/elasticsearch/xpack/inference/mapper/SemanticTextField.java (L55-83)
```java
public record SemanticTextField(
    boolean useLegacyFormat,
    String fieldName,
    @Nullable List<String> originalValues,
    InferenceResult inference,
    XContentType contentType
) implements ToXContentObject {

    static final String TEXT_FIELD = "text";
    static final String INFERENCE_FIELD = "inference";
    public static final String INFERENCE_ID_FIELD = "inference_id";
    static final String SEARCH_INFERENCE_ID_FIELD = "search_inference_id";
    static final String CHUNKS_FIELD = "chunks";
    static final String CHUNKED_EMBEDDINGS_FIELD = "embeddings";
    public static final String CHUNKED_TEXT_FIELD = "text";
    static final String CHUNKED_OFFSET_FIELD = "offset";
    static final String CHUNKED_START_OFFSET_FIELD = "start_offset";
    static final String CHUNKED_END_OFFSET_FIELD = "end_offset";
    public static final String MODEL_SETTINGS_FIELD = "model_settings";
    static final String CHUNKING_SETTINGS_FIELD = "chunking_settings";

    public record InferenceResult(
        String inferenceId,
        MinimalServiceSettings modelSettings,
        ChunkingSettings chunkingSettings,
        Map<String, List<Chunk>> chunks
    ) {}

    public record Chunk(@Nullable String text, int startOffset, int endOffset, BytesReference rawEmbeddings) {}
```

**File:** x-pack/plugin/inference/src/main/java/org/elasticsearch/xpack/inference/InferencePlugin.java (L813-820)
```java
    @Override
    public List<QueryRewriteInterceptor> getQueryRewriteInterceptors() {
        return List.of(
            new SemanticKnnVectorQueryRewriteInterceptor(),
            new SemanticMatchQueryRewriteInterceptor(),
            new SemanticSparseVectorQueryRewriteInterceptor()
        );
    }
```

**File:** x-pack/plugin/inference/src/main/java/org/elasticsearch/xpack/inference/queries/SemanticQueryBuilder.java (L291-303)
```java
    protected QueryBuilder doRewrite(QueryRewriteContext queryRewriteContext) {
        SearchExecutionContext searchExecutionContext = queryRewriteContext.convertToSearchExecutionContext();
        if (searchExecutionContext != null) {
            return doRewriteBuildSemanticQuery(searchExecutionContext);
        }

        ResolvedIndices resolvedIndices = queryRewriteContext.getResolvedIndices();
        if (resolvedIndices != null) {
            return doRewriteGetInferenceResults(queryRewriteContext);
        }

        return this;
    }
```

**File:** x-pack/plugin/inference/src/main/java/org/elasticsearch/xpack/inference/queries/SemanticQueryBuilder.java (L305-345)
```java
    private QueryBuilder doRewriteBuildSemanticQuery(SearchExecutionContext searchExecutionContext) {
        MappedFieldType fieldType = searchExecutionContext.getFieldType(fieldName);
        if (fieldType == null) {
            return new MatchNoneQueryBuilder();
        } else if (fieldType instanceof SemanticTextFieldMapper.SemanticTextFieldType semanticTextFieldType) {
            if (inferenceResultsMap == null) {
                // This should never happen, but throw on it in case it ever does
                throw new IllegalStateException(
                    "No inference results set for [" + semanticTextFieldType.typeName() + "] field [" + fieldName + "]"
                );
            }

            String inferenceId = semanticTextFieldType.getSearchInferenceId();
            InferenceResults inferenceResults = getSingleInferenceResult(inferenceResultsMap);
            if (inferenceResults == null) {
                inferenceResults = inferenceResultsMap.get(
                    new FullyQualifiedInferenceId(searchExecutionContext.getLocalClusterAlias(), inferenceId)
                );
            }

            if (inferenceResults == null) {
                throw new IllegalStateException(
                    "No inference results set for ["
                        + semanticTextFieldType.typeName()
                        + "] field ["
                        + fieldName
                        + "] with inference ID ["
                        + inferenceId
                        + "]"
                );
            }

            return semanticTextFieldType.semanticQuery(inferenceResults, searchExecutionContext.requestSize(), boost(), queryName());
        } else if (lenient != null && lenient) {
            return new MatchNoneQueryBuilder();
        } else {
            throw new IllegalArgumentException(
                "Field [" + fieldName + "] of type [" + fieldType.typeName() + "] does not support " + NAME + " queries"
            );
        }
    }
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

**File:** x-pack/plugin/inference/src/test/java/org/elasticsearch/xpack/inference/queries/SemanticQueryBuilderTests.java (L248-261)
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
```

**File:** docs/reference/elasticsearch/mapping-reference/semantic-text-reference.md (L144-162)
```markdown
## Chunking [chunking-behavior]

{{infer-cap}} endpoints have a limit on the amount of text they can process. To
allow for large amounts of text to be used in semantic search, `semantic_text`
automatically generates smaller passages if needed, called chunks.

Each chunk refers to a passage of the text and the corresponding embedding
generated from it. When querying, the individual passages will be automatically
searched for each document, and the most relevant passage will be used to
compute a score.

Chunks are stored as start and end character offsets rather than as separate
text strings. These offsets point to the exact location of each chunk within the
original input text.

You can [pre-chunk content](./semantic-text-ingestions.md#pre-chunking) by providing text as arrays before indexing.

Refer to the [{{infer-cap}} API documentation](https://www.elastic.co/docs/api/doc/elasticsearch/operation/operation-inference-put#operation-inference-put-body-application-json-chunking_settings) for values for `chunking_settings` and to [Configuring chunking](docs-content://explore-analyze/elastic-inference/inference-api.md#infer-chunking-config) to learn about different chunking strategies.

```
