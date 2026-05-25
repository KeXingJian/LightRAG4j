以下是 Elasticsearch 中 AI 相关功能与特性的全面概览：

---

## 一、推理 API（Inference API）

Elasticsearch 通过 `InferencePlugin` 提供统一的推理框架，支持对接多种外部 AI 服务。

### 支持的第三方 AI 服务 [1](#0-0)

目前集成的服务包括：

| 服务 | 类 |
|---|---|
| OpenAI | `OpenAiService` |
| Anthropic | `AnthropicService` |
| Amazon Bedrock | `AmazonBedrockService` |
| Azure AI Studio | `AzureAiStudioService` |
| Azure OpenAI | `AzureOpenAiService` |
| Google AI Studio | `GoogleAiStudioService` |
| Google Vertex AI | `GoogleVertexAiService` |
| Cohere | `CohereService` |
| HuggingFace | `HuggingFaceService` |
| Mistral | `MistralService` |
| DeepSeek | `DeepSeekService` |
| Groq | `GroqService` |
| NVIDIA | `NvidiaService` |
| AWS SageMaker | `SageMakerService` |
| Llama | `LlamaService` |
| Elastic 内置 | `ElasticInferenceService` / `ElasticsearchInternalService` |

### 支持的任务类型

推理 API 支持以下任务类型： [2](#0-1)

- `text_embedding` — 稠密向量文本嵌入
- `sparse_embedding` — 稀疏向量嵌入（ELSER）
- `rerank` — 重排序
- `completion` — 文本生成（LLM）
- `chat_completion` — 对话补全
- `embedding` — 通用嵌入

---

## 二、语义搜索

### 1. `semantic_text` 字段类型

`semantic_text` 是最简便的语义搜索入口，自动处理嵌入生成、分块和索引配置： [3](#0-2)

- 自动配置映射（`sparse_vector` 或 `dense_vector`）
- 索引时自动生成 embedding
- 自动对长文本分块（chunking）
- 支持独立的 `inference_id`（索引时）和 `search_inference_id`（查询时）

实现类为 `SemanticTextFieldMapper`： [4](#0-3)

### 2. ELSER（Elastic Learned Sparse EncodeR）

Elastic 自研的稀疏向量语义搜索模型，通过 `sparse_vector` 字段类型使用： [5](#0-4)

- 默认模型：`.elser_model_2` / `.elser_model_2_linux-x86_64`
- 最大 chunk 大小：300 tokens
- 支持 token pruning 优化查询性能

### 3. 向量查询 [6](#0-5)

- **`knn` query** — 近似 k 近邻搜索（`dense_vector` 字段）
- **`sparse_vector` query** — 稀疏向量搜索（ELSER）
- **`semantic` query** — 直接对 `semantic_text` 字段进行语义搜索

---

## 三、ES|QL 中的 AI 命令

ES|QL 查询语言内置了多个 AI 增强命令：

### `RERANK` 命令

使用推理模型对搜索结果重新打分： [7](#0-6)

```esql
FROM books METADATA _score
| WHERE description:"vegetarian recipes"
| SORT _score DESC
| LIMIT 100
| RERANK "healthy quick meals" ON description
| LIMIT 5
```

默认限制处理 1000 行，可通过 `esql.command.rerank.limit` 集群设置调整。

### `COMPLETION` 命令

在 ES|QL 查询中直接调用 LLM 进行文本生成： [8](#0-7)

```esql
FROM cooking_blog
| LIMIT 3
| EVAL prompt = CONCAT("Summarize: ", title)
| COMPLETION summary = prompt WITH { "inference_id": "my_llm_endpoint" }
```

支持问答、摘要、翻译、内容改写等任务，默认限制 100 行。

### `TEXT_EMBEDDING` 函数

在 ES|QL 中生成文本向量，可用于精确向量相似度计算： [9](#0-8)

### `KNN` 函数

在 ES|QL `WHERE` 子句中执行近似 kNN 搜索： [10](#0-9)

### `TOP_SNIPPETS` 函数

提取与查询最相关的文本片段，适合 LLM 上下文工程（减少 token 消耗）： [11](#0-10)

---

## 四、ML 训练模型（NLP）

通过 `x-pack/plugin/ml` 支持在 Elasticsearch 内部部署 PyTorch 模型，支持的 NLP 任务类型包括： [12](#0-11)

| 任务 | 结果类型 |
|---|---|
| 命名实体识别（NER） | `NerResults` |
| 文本分类 | `NlpClassificationInferenceResults` |
| 文本嵌入 | `MlChunkedTextEmbeddingFloatResults` |
| 填充掩码（Fill Mask） | `FillMaskResults` |
| 问答 | `QuestionAnsweringInferenceResults` |
| 文本相似度 | `TextSimilarityInferenceResults` |
| 稀疏嵌入（ELSER） | `MlChunkedTextExpansionResults` |

支持的 tokenizer 包括 BERT、RoBERTa、MPNet、XLM-RoBERTa、DeBERTa v2 等。

---

## 五、混合搜索（Hybrid Search）

结合词法搜索与语义搜索，通过 `FUSE` 命令（ES|QL）或 `bool` 查询（Query DSL）实现： [13](#0-12)

---

## 六、架构总结

```mermaid
graph TB
    subgraph "AI 功能层"
        InferenceAPI["推理 API\n/_inference"]
        SemanticText["semantic_text 字段"]
        ELSER["ELSER 稀疏向量"]
        KNN["kNN 向量搜索"]
    end

    subgraph "ES|QL AI 命令"
        RERANK["RERANK\n语义重排序"]
        COMPLETION["COMPLETION\nLLM 文本生成"]
        TEXT_EMB["TEXT_EMBEDDING\n向量生成"]
        KNN_FUNC["KNN 函数"]
    end

    subgraph "外部 AI 服务"
        OpenAI["OpenAI"]
        Anthropic["Anthropic"]
        Cohere["Cohere"]
        HF["HuggingFace"]
        Others["...20+ 服务"]
    end

    InferenceAPI --> OpenAI
    InferenceAPI --> Anthropic
    InferenceAPI --> Cohere
    InferenceAPI --> HF
    InferenceAPI --> Others

    SemanticText --> InferenceAPI
    ELSER --> InferenceAPI
    RERANK --> InferenceAPI
    COMPLETION --> InferenceAPI
    TEXT_EMB --> InferenceAPI
    KNN_FUNC --> KNN
```

### Citations

**File:** x-pack/plugin/inference/src/main/java/org/elasticsearch/xpack/inference/InferencePlugin.java (L138-182)
```java
import org.elasticsearch.xpack.inference.services.ai21.Ai21Service;
import org.elasticsearch.xpack.inference.services.alibabacloudsearch.AlibabaCloudSearchService;
import org.elasticsearch.xpack.inference.services.amazonbedrock.AmazonBedrockService;
import org.elasticsearch.xpack.inference.services.amazonbedrock.client.AmazonBedrockRequestSender;
import org.elasticsearch.xpack.inference.services.anthropic.AnthropicService;
import org.elasticsearch.xpack.inference.services.azureaistudio.AzureAiStudioService;
import org.elasticsearch.xpack.inference.services.azureopenai.AzureOpenAiService;
import org.elasticsearch.xpack.inference.services.cohere.CohereService;
import org.elasticsearch.xpack.inference.services.contextualai.ContextualAiService;
import org.elasticsearch.xpack.inference.services.custom.CustomService;
import org.elasticsearch.xpack.inference.services.deepseek.DeepSeekService;
import org.elasticsearch.xpack.inference.services.elastic.ElasticInferenceService;
import org.elasticsearch.xpack.inference.services.elastic.ElasticInferenceServiceSettings;
import org.elasticsearch.xpack.inference.services.elastic.authorization.AuthorizationPoller;
import org.elasticsearch.xpack.inference.services.elastic.authorization.AuthorizationTaskExecutor;
import org.elasticsearch.xpack.inference.services.elastic.authorization.ElasticInferenceServiceAuthorizationRequestHandler;
import org.elasticsearch.xpack.inference.services.elastic.ccm.CCMAuthenticationApplierFactory;
import org.elasticsearch.xpack.inference.services.elastic.ccm.CCMCache;
import org.elasticsearch.xpack.inference.services.elastic.ccm.CCMEnablementService;
import org.elasticsearch.xpack.inference.services.elastic.ccm.CCMFeature;
import org.elasticsearch.xpack.inference.services.elastic.ccm.CCMIndex;
import org.elasticsearch.xpack.inference.services.elastic.ccm.CCMInformedSettings;
import org.elasticsearch.xpack.inference.services.elastic.ccm.CCMPersistentStorageService;
import org.elasticsearch.xpack.inference.services.elastic.ccm.CCMService;
import org.elasticsearch.xpack.inference.services.elastic.ccm.CCMSettings;
import org.elasticsearch.xpack.inference.services.elasticsearch.ElasticsearchInternalService;
import org.elasticsearch.xpack.inference.services.fireworksai.FireworksAiService;
import org.elasticsearch.xpack.inference.services.googleaistudio.GoogleAiStudioService;
import org.elasticsearch.xpack.inference.services.googlevertexai.GoogleVertexAiService;
import org.elasticsearch.xpack.inference.services.groq.GroqService;
import org.elasticsearch.xpack.inference.services.huggingface.HuggingFaceService;
import org.elasticsearch.xpack.inference.services.huggingface.elser.HuggingFaceElserService;
import org.elasticsearch.xpack.inference.services.ibmwatsonx.IbmWatsonxService;
import org.elasticsearch.xpack.inference.services.jinaai.JinaAIService;
import org.elasticsearch.xpack.inference.services.llama.LlamaService;
import org.elasticsearch.xpack.inference.services.mistral.MistralService;
import org.elasticsearch.xpack.inference.services.nvidia.NvidiaService;
import org.elasticsearch.xpack.inference.services.openai.OpenAiService;
import org.elasticsearch.xpack.inference.services.openshiftai.OpenShiftAiService;
import org.elasticsearch.xpack.inference.services.sagemaker.SageMakerClient;
import org.elasticsearch.xpack.inference.services.sagemaker.SageMakerService;
import org.elasticsearch.xpack.inference.services.sagemaker.model.SageMakerConfiguration;
import org.elasticsearch.xpack.inference.services.sagemaker.model.SageMakerModelBuilder;
import org.elasticsearch.xpack.inference.services.sagemaker.schema.SageMakerSchemas;
import org.elasticsearch.xpack.inference.services.voyageai.VoyageAIService;
```

**File:** rest-api-spec/src/main/resources/rest-api-spec/api/inference.inference.json (L40-48)
```json
              "options": [
                "chat_completion",
                "completion",
                "embedding",
                "rerank",
                "sparse_embedding",
                "text_embedding"
              ]
            },
```

**File:** docs/reference/elasticsearch/mapping-reference/semantic-text.md (L16-21)
```markdown
The `semantic_text` field type simplifies [semantic search](docs-content://solutions/search/semantic-search.md) by providing sensible defaults that automate most of the manual work typically required for vector search. Using `semantic_text`, you don't have to manually configure mappings, set up ingestion pipelines, or handle chunking. The field type automatically:

- Configures index mappings: Chooses the correct field type (`sparse_vector` or `dense_vector`), dimensions, similarity functions, and storage optimizations based on the {{infer}} endpoint.
- Generates embeddings during indexing: Automatically generates embeddings when you index documents, without requiring ingestion pipelines or {{infer}} processors.
- Handles chunking: Automatically chunks long text documents during indexing.

```

**File:** x-pack/plugin/inference/src/main/java/org/elasticsearch/xpack/inference/mapper/SemanticTextFieldMapper.java (L132-162)
```java
public class SemanticTextFieldMapper extends FieldMapper implements InferenceFieldMapper {
    private static final Logger logger = LogManager.getLogger(SemanticTextFieldMapper.class);

    public static final NodeFeature SEMANTIC_TEXT_IN_OBJECT_FIELD_FIX = new NodeFeature("semantic_text.in_object_field_fix");
    public static final NodeFeature SEMANTIC_TEXT_SINGLE_FIELD_UPDATE_FIX = new NodeFeature("semantic_text.single_field_update_fix");
    public static final NodeFeature SEMANTIC_TEXT_DELETE_FIX = new NodeFeature("semantic_text.delete_fix");
    public static final NodeFeature SEMANTIC_TEXT_ZERO_SIZE_FIX = new NodeFeature("semantic_text.zero_size_fix");
    public static final NodeFeature SEMANTIC_TEXT_ALWAYS_EMIT_INFERENCE_ID_FIX = new NodeFeature(
        "semantic_text.always_emit_inference_id_fix"
    );
    public static final NodeFeature SEMANTIC_TEXT_HANDLE_EMPTY_INPUT = new NodeFeature("semantic_text.handle_empty_input");
    public static final NodeFeature SEMANTIC_TEXT_SKIP_INFERENCE_FIELDS = new NodeFeature("semantic_text.skip_inference_fields");
    public static final NodeFeature SEMANTIC_TEXT_BIT_VECTOR_SUPPORT = new NodeFeature("semantic_text.bit_vector_support");
    public static final NodeFeature SEMANTIC_TEXT_SUPPORT_CHUNKING_CONFIG = new NodeFeature("semantic_text.support_chunking_config");
    public static final NodeFeature SEMANTIC_TEXT_EXCLUDE_SUB_FIELDS_FROM_FIELD_CAPS = new NodeFeature(
        "semantic_text.exclude_sub_fields_from_field_caps"
    );
    public static final NodeFeature SEMANTIC_TEXT_INDEX_OPTIONS = new NodeFeature("semantic_text.index_options");
    public static final NodeFeature SEMANTIC_TEXT_INDEX_OPTIONS_WITH_DEFAULTS = new NodeFeature(
        "semantic_text.index_options_with_defaults"
    );
    public static final NodeFeature SEMANTIC_TEXT_SPARSE_VECTOR_INDEX_OPTIONS = new NodeFeature(
        "semantic_text.sparse_vector_index_options"
    );
    public static final NodeFeature SEMANTIC_TEXT_UPDATABLE_INFERENCE_ID = new NodeFeature("semantic_text.updatable_inference_id");
    public static final NodeFeature SEMANTIC_TEXT_AUTO_PREFILTERING = new NodeFeature("semantic_text.auto_prefiltering");
    public static final NodeFeature SEMANTIC_TEXT_BFLOAT16_SUPPORT = new NodeFeature("semantic_text.bfloat16_support");

    public static final String CONTENT_TYPE = "semantic_text";
    public static final String DEFAULT_FALLBACK_ELSER_INFERENCE_ID = DEFAULT_ELSER_ID;
    public static final String DEFAULT_EIS_ELSER_INFERENCE_ID = DEFAULT_ELSER_ENDPOINT_ID_V2;
```

**File:** x-pack/plugin/inference/src/main/java/org/elasticsearch/xpack/inference/services/elasticsearch/ElserInternalModel.java (L15-43)
```java
public class ElserInternalModel extends ElasticsearchInternalModel {

    // Ensure that inference endpoints based on ELSER don't go past its truncation window of 512 tokens
    public static final int ELSER_MAX_WINDOW_SIZE = 300;

    public ElserInternalModel(
        String inferenceEntityId,
        TaskType taskType,
        String service,
        ElserInternalServiceSettings serviceSettings,
        ElserMlNodeTaskSettings taskSettings,
        ChunkingSettings chunkingSettings
    ) {
        this(new ModelConfigurations(inferenceEntityId, taskType, service, serviceSettings, taskSettings, chunkingSettings));
    }

    public ElserInternalModel(ModelConfigurations modelConfigurations) {
        super(modelConfigurations);
        var chunkingSettings = modelConfigurations.getChunkingSettings();

        if (chunkingSettings != null && chunkingSettings.maxChunkSize() != null && chunkingSettings.maxChunkSize() > ELSER_MAX_WINDOW_SIZE)
            throw new IllegalArgumentException(
                Strings.format(
                    "ELSER based models do not support chunk sizes larger than %d. Requested chunk size: %d",
                    ELSER_MAX_WINDOW_SIZE,
                    chunkingSettings.maxChunkSize()
                )
            );
    }
```

**File:** docs/reference/query-languages/query-dsl/vector-queries.md (L1-18)
```markdown
---
mapped_pages:
  - https://www.elastic.co/guide/en/elasticsearch/reference/current/vector-queries.html
---

# Vector queries [vector-queries]

Vector queries are specialized queries that work on vector fields to efficiently perform [semantic search](docs-content://solutions/search/semantic-search.md).

[`knn` query](/reference/query-languages/query-dsl/query-dsl-knn-query.md)
:   A query that finds the *k* nearest vectors to a query vector for [`dense_vector`](/reference/elasticsearch/mapping-reference/dense-vector.md) fields, as measured by a similarity metric.

[`sparse_vector` query](/reference/query-languages/query-dsl/query-dsl-sparse-vector-query.md)
:   A query used to search [`sparse_vector`](/reference/elasticsearch/mapping-reference/sparse-vector.md) field types.

[`semantic` query](/reference/query-languages/query-dsl/query-dsl-semantic-query.md)
:   A query that allows you to perform semantic search on [`semantic_text`](/reference/elasticsearch/mapping-reference/semantic-text.md) fields.

```

**File:** docs/reference/query-languages/esql/_snippets/commands/layout/rerank.md (L1-10)
```markdown

```yaml {applies_to}
serverless: ga
stack: preview 9.2-9.3, ga 9.4.0+
```

The `RERANK` command uses an inference model to compute a new relevance score
for an initial set of documents, directly within your ES|QL queries.

::::{tab-set}
```

**File:** docs/reference/query-languages/esql/_snippets/commands/layout/completion.md (L1-10)
```markdown

```yaml {applies_to}
serverless: ga
stack: preview 9.1.0, ga 9.3.0
```

The `COMPLETION` command allows you to send prompts and context to a Large Language Model (LLM) directly within your ES|QL queries, to perform text generation tasks.

:::::{important}
**Every row processed by the COMPLETION command generates a separate API call to the LLM endpoint.**
```

**File:** x-pack/plugin/esql/src/test/java/org/elasticsearch/xpack/esql/analysis/AnalyzerTests.java (L4253-4268)
```java
    public void testTextEmbeddingFunctionResolveType() {
        LogicalPlan plan = analyze(
            String.format(Locale.ROOT, """
                FROM books METADATA _score| EVAL embedding = TEXT_EMBEDDING("italian food recipe", "%s")""", TEXT_EMBEDDING_INFERENCE_ID),
            "mapping-books.json"
        );

        Eval eval = as(as(plan, Limit.class).child(), Eval.class);
        assertThat(eval.fields(), hasSize(1));
        Alias alias = as(eval.fields().get(0), Alias.class);
        assertThat(alias.name(), equalTo("embedding"));

        TextEmbedding function = as(alias.child(), TextEmbedding.class);

        assertThat(function.foldable(), equalTo(true));
        assertThat(function.dataType(), equalTo(DENSE_VECTOR));
```

**File:** x-pack/plugin/esql/src/main/java/org/elasticsearch/xpack/esql/expression/function/vector/Knn.java (L85-93)
```java
    @FunctionInfo(
        returnType = "boolean",
        description = "Finds the k nearest vectors to a query vector, as measured by a similarity metric. "
            + "knn function finds nearest vectors through approximate search on indexed dense_vectors or semantic_text fields.",
        examples = { @Example(file = "knn-function", tag = "knn-function") },
        appliesTo = {
            @FunctionAppliesTo(lifeCycle = FunctionAppliesToLifecycle.PREVIEW, version = "9.2.0"),
            @FunctionAppliesTo(lifeCycle = FunctionAppliesToLifecycle.GA, version = "9.4.0") }
    )
```

**File:** docs/reference/query-languages/esql/esql-search-tutorial.md (L511-528)
```markdown
| FORK (
    WHERE title:"vegetarian curry" <1>
    | SORT _score DESC
    | LIMIT 5
) (
    WHERE semantic_description:"easy vegetarian curry recipes" <2>
    | SORT _score DESC
    | LIMIT 5
)
| FUSE LINEAR WITH { "weights": { "fork1": 0.7, "fork2": 0.3 } } <3>
| KEEP title, description, rating, _score
| SORT _score DESC
| LIMIT 5
```

1. Lexical search on the title field (70% weight)
2. Semantic search on the semantic_description field (30% weight)
3. Merge results using linear combination with explicit weights
```

**File:** docs/reference/query-languages/esql/esql-search-tutorial.md (L591-601)
```markdown
### Extract relevant snippets with `TOP_SNIPPETS`

```{applies_to}
stack: preview 9.3
serverless: preview
```

The [`TOP_SNIPPETS` function](/reference/query-languages/esql/functions-operators/search-functions/top-snippets.md) is like the [`CHUNK` function](/reference/query-languages/esql/functions-operators/string-functions/chunk.md) with additional relevance ranking capabilities. `TOP_SNIPPETS` ranks chunks by relevance to your query and returns only the top matches.

This is very useful for context engineering with LLMs: instead of sending entire field values, you send only the most relevant portions. This reduces token costs, helps you stay within context limits, and avoids the ["lost in the middle"](https://arxiv.org/abs/2307.03172) problem where important information is overlooked in large blocks of text.

```

**File:** x-pack/plugin/core/src/main/java/org/elasticsearch/xpack/core/ml/inference/MlInferenceNamedXContentProvider.java (L23-36)
```java
import org.elasticsearch.xpack.core.ml.inference.results.ClassificationInferenceResults;
import org.elasticsearch.xpack.core.ml.inference.results.ErrorInferenceResults;
import org.elasticsearch.xpack.core.ml.inference.results.FillMaskResults;
import org.elasticsearch.xpack.core.ml.inference.results.MlChunkedTextEmbeddingFloatResults;
import org.elasticsearch.xpack.core.ml.inference.results.MlChunkedTextExpansionResults;
import org.elasticsearch.xpack.core.ml.inference.results.MlDenseEmbeddingResults;
import org.elasticsearch.xpack.core.ml.inference.results.NerResults;
import org.elasticsearch.xpack.core.ml.inference.results.NlpClassificationInferenceResults;
import org.elasticsearch.xpack.core.ml.inference.results.PyTorchPassThroughResults;
import org.elasticsearch.xpack.core.ml.inference.results.QuestionAnsweringInferenceResults;
import org.elasticsearch.xpack.core.ml.inference.results.RegressionInferenceResults;
import org.elasticsearch.xpack.core.ml.inference.results.TextExpansionResults;
import org.elasticsearch.xpack.core.ml.inference.results.TextSimilarityInferenceResults;
import org.elasticsearch.xpack.core.ml.inference.results.WarningInferenceResults;
```
