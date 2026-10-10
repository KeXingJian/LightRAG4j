# LightRAG4j 基准测试设计方案

> 目的:对 LightRAG4j 的 **分块 / 图谱索引 / 双层检索 / 答案生成 / 存储层** 建立可量化、可对比、可回归的性能基线,定位瓶颈并验证调参效果。
>
> 适用范围:**中文语料**。所有评估维度、数据集与指标均对齐业界已发表基准,保证结果可复现、可对比、有据可依。

---

## 0. 权威背书与参照(方案依据)

本方案的设计**不是拍脑袋**,而是对齐以下已发表论文/基准/工具的方法论:

### 0.1 方法主参照:LightRAG 论文(本项目即其 Java 移植)

| 项 | 出处 | 本方案如何对齐 |
|---|---|---|
| 评估数据集 | LightRAG (EMNLP 2025 Findings, arXiv:2410.05779) 使用 **UltraDomain**(Qian et al., 2024, arXiv:2401.17043) 的 4 个领域子集 | 采用其"多领域 × 教科书级语料 + 全局问题集"范式(本文案改用中文等价语料) |
| 生成质量评估 | 论文 §4.1: **LLM-as-judge 四维度** Comprehensiveness / Diversity / Empowerment / Overall,交替答案位置算 **win rate** | 直接沿用四维度 + win rate 判定(§2) |
| 检索评估 | 论文图检索→ 实体/关系/文本三部分进上下文 | 对齐为实体命中/关系命中/段落命中(§4.3) |
| 成本与增量评估 | 论文 RQ4: token 成本、增量更新适应 | 保留 token 成本指标(§2) |

### 0.2 中文语料基准(背书数据集)

| 基准 | 出处 | 语言 | 说明 |
|---|---|---|---|
| **CRUD-RAG** | arXiv:2401.17043,IAAR-Shanghai | 中文 | **首个全面中文 RAG 基准**;36,166 测试样本 + 8 万+ 新闻文档语料;四大场景 Create/Read/Update/Delete;支持 ROUGE/BLEU/BERTScore/RAGQuestEval 指标 |
| **DuReader_retrieval** | 百度 DuReader 2.0 派生 | 中文 | 大规模中文检索/阅读理解数据集,8.6 万训练样本,适合评估检索命中 |
| **C-MTEB** | arXiv:2311.09210 | 中文 | 中文文本嵌入基准,用于验证 embedding 检索质量与维度设定 |
| **中文 Wikipedia dump** | 维基百科 | 中文 | 开放语料,实体/关系密集,可自建 QA 集 |
| **UltraDomain** | arXiv:2401.17043 | **英文**(仅参考结构) | LightRAG 原论文用,但为英文;本方案**不采用**,仅借鉴其"领域教科书 + 全局问题"的组织方式 |

### 0.3 评估框架背书

| 框架 | 出处 | 用途 |
|---|---|---|
| **RAGAS** | arXiv:2309.15217 | 无参考答案自动评估:faithfulness / answer relevancy / context precision / context recall。**LightRAG 官方仓库已集成 RAGAS** |
| **LLM-as-judge** | LightRAG 论文 §9.3.4 | 有参考答案的对比评估,win rate 判定 |
| **BEIR 式检索指标** | arXiv:2104.08663 | nDCG@k / Recall@k 检索质量口径 |

> 结论:**背书的三角结构** = LightRAG 论文(方法) + CRUD-RAG/DuReader(中文语料) + RAGAS/LLM-as-judge(评估)。

```mermaid
flowchart LR
    subgraph M["方法背书"]
        A["LightRAG 论文<br/>EMNLP 2025 Findings<br/>arXiv:2410.05779"]
        A --> A1["四维度 win rate<br/>LLM-as-judge"]
        A --> A2["多领域语料范式<br/>(UltraDomain 结构,不用其英文数据)"]
    end
    subgraph D["中文语料背书"]
        B["CRUD-RAG<br/>arXiv:2401.17043"]
        C["DuReader_retrieval"]
        E["C-MTEB / 中文Wikipedia"]
    end
    subgraph Eval["评估框架背书"]
        F["RAGAS<br/>arXiv:2309.15217"]
        G["LLM-as-judge"]
        H["BEIR 检索指标<br/>arXiv:2104.08663"]
    end
    M --> Bench["LightRAG4j 中文基准"]
    D --> Bench
    Eval --> Bench
```

---

## 1. 基准测试目标

| # | 目标 | 对应模块 |
|---|---|---|
| 1 | 量化**文档导入吞吐**:docs/min、chunks/min、token 消耗/文档 | SemanticChunker → GraphIndexer |
| 2 | 量化**检索延迟**:p50/p95/p99,区分 local/global/hybrid 三模式 | DualLevelRetriever |
| 3 | 量化**答案生成延迟**与上下文预算截断命中率 | AnswerGenerator |
| 4 | 量化**存储层**:Neo4j upsert/全文检索、Qdrant 向量检索(带/不带预过滤) | Neo4jGraphStorage / QdrantVectorStorage |
| 5 | 建立**检索质量基线**:命中率、RRF 融合稳定性 | DualLevelRetriever + RrfFusionEngine |
| 6 | 验证**配置敏感性**:chunk-size / overlap / topK / candidate-limit / mode | 全部 |

---

## 2. 指标定义

> 指标分两类:**性能指标**(延迟/吞吐/成本)与 **质量指标**(对齐 LightRAG 论文 + RAGAS)。

### 2.1 性能指标

| 指标 | 单位 | 说明 |
|---|---|---|
| **Throughput** | docs/min、chunks/min | 导入吞吐 |
| **Latency (p50/p95/p99/mean)** | ms | 各阶段端到端耗时 |
| **Token 成本** | input/output token | LLM 调用量,可折算金额(对齐论文 RQ4) |
| **LLM 调用次数** | 次/文档、次/查询 | 反映 API 压力 |
| **截断率** | % | 上下文预算不足被截断的查询占比 |

### 2.2 质量指标(对齐 LightRAG 论文 §4.1)

采用 **LLM-as-judge 四维度**,逐查询对比"被测配置 vs 基线配置"答案,交替位置算 win rate:

| 维度 | 判定标准(来自论文) |
|---|---|
| **Comprehensiveness (全面性)** | 答案是否涵盖问题的所有方面与细节 |
| **Diversity (多样性)** | 答案是否从不同角度/视角给出丰富见解 |
| **Empowerment (赋能)** | 答案是否帮助读者理解主题并做出有依据的判断 |
| **Overall (综合)** | 前三维度的综合表现,判定整体更优者 |

### 2.3 检索质量指标(对齐 RAGAS / BEIR)

| 指标 | 说明 |
|---|---|
| **命中率 (HitRate)** | 检索召回到 ground-truth 实体/关系/段落的查询占比 |
| **Recall@k / nDCG@k** | BEIR 口径检索质量 |
| **RRF 稳定性** | 同查询多次运行结果一致性(方差/重复率) |
| **Faithfulness (忠实度)** | RAGAS:答案是否基于检索上下文、无幻觉 |
| **Context Precision/Recall** | RAGAS:检索上下文相关性/完整性 |

---

## 3. 分层架构

```mermaid
flowchart TB
    subgraph L0["L0 纯 JVM 基准 (无需外部服务)"]
        A1["SemanticChunkerBench<br/>分块逻辑 + Mock LLM"]
        A2["RrfFusionBench<br/>RRF 融合算法"]
        A3["TupleParserBench<br/>LLM Tuple 输出解析"]
        A4["UtilsBench<br/>cosine / containsChinese"]
    end

    subgraph L1["L1 存储基准 (需 Neo4j + Qdrant)"]
        B1["Neo4jStorageBench<br/>upsert / fulltext / 邻居扩展"]
        B2["QdrantStorageBench<br/>upsert / search / 预过滤"]
    end

    subgraph L2["L2 核心链路基准 (需 LLM API)"]
        C1["GraphIndexerBench<br/>索引吞吐 + token 成本"]
        C2["RetrieverBench<br/>三模式延迟 + 命中率"]
        C3["AnswerGenBench<br/>生成延迟 + 截断率"]
    end

    subgraph L3["L3 端到端基准 (HTTP API)"]
        D1["ImportE2EBench<br/>并发导入"]
        D2["QueryE2EBench<br/>并发查询"]
    end

    L0 --> L1 --> L2 --> L3
    L0 -. "CI 可跑" .-> E["CI (无外部依赖)"]
    L1 -. "需 docker-compose" .-> F["Bench 环境"]
    L2 -. "需 API Key" .-> F
    L3 -. "需全栈" .-> F
```

---

## 4. 数据集设计(仅中文)

> 设计原则:优先使用**已发表的中文基准数据**,合成语料仅作为无外部数据时的兜底与冒烟测试。所有语料实体/关系密集,否则图谱索引无区分度(背书:CRUD-RAG 选用新闻/百科类知识密集语料)。

### 4.1 数据集分层(对接中文权威语料)

| 层级 | 推荐来源 | 规模 | 用途 |
|---|---|---|---|
| S (小) | 合成语料(见 4.2) | ~10KB | 快速冒烟(CI) |
| M (中) | **CRUD-RAG 子集** / 中文 Wikipedia 章节 | ~100KB | 标准基线 |
| L (大) | **CRUD-RAG 完整** / **DuReader_retrieval** / 中文 Wikipedia dump | ~1MB+ | 压测 |

**推荐中文语料清单**:

| 基准 | 语言 | 获取 | 特点 |
|---|---|---|---|
| **CRUD-RAG** | 中文 | `github.com/IAAR-Shanghai/CRUD_RAG` | 8 万+ 新闻文档,36K 测试样本,自带 QA 集与 ground truth,权威背书首选 |
| **DuReader_retrieval** | 中文 | 百度开放平台 | 86K 训练 + 6K 测试,检索/问答配套,适合 Recall@k 评估 |
| **中文 Wikipedia** | 中文 | Wiki dump + 自建 QA | 实体/关系最密集,自由控制规模 |
| **C-MTEB** | 中文 | `huggingface.co/.../C-MTEB` | 纯 embedding 检索质量验证(L1 层用) |

> 注意:**UltraDomain 为英文语料**(LightRAG 论文用它),本文案明确不使用,仅借鉴其"领域 + 全局问题集"的组织范式。

### 4.2 合成语料生成器(兜底,node.js)

当无法下载上述公开语料时使用,保证可控可复现:

```javascript
// scripts/gen-corpus.mjs — 按模板生成 N 个实体/关系中文语料
const entities = Array.from({length: 200}, (_, i) => `实体${i}`);
// 随机生成 "实体A 与 实体B 存在<关系>..." 句式段落,控制实体/关系密度
```

> 说明:使用 node.js 生成(项目约定,不用 Python 解析复杂文件)。生成器输出同 4.3 的标准目录结构,便于无缝替换为真实语料。

### 4.3 数据集约定与准备工具

**统一规范**:`benchmark/dataset/` 下每个语料一个子目录,内含:
- `raw/` — 原始 `.txt/.md/.doc` 文件(中文)
- `queries.json` — 查询集 + ground truth
- `manifest.json` — 元信息(来源、领域、语言=zh、token 数)

```json
// queries.json 通用 schema (中文)
[
  {
    "id": "Q1",
    "query": "<语料内事实型中文问题>",
    "expectedEntities": ["实体A", "实体B"],
    "expectedPassage": "chunk-<hash>",
    "mode": "hybrid",
    "type": "fact|relation|summary"
  }
]
```

**导入 CRUD-RAG 的处理**:CRUD-RAG 的 QA 集已是中文标注(问题 + 答案 + 支持段落),可直接转成 `queries.json`,其支持段落可作为 `expectedPassage` 与 `expectedEntities` 的来源。

### 4.4 查询集 (query set)

- 每条语料配套 **20~50 条**中文问题(优先复用 CRUD-RAG 自带 QA,其次人工标注/合成)。
- 查询分三型(对齐 RAG 主流任务分类):**事实型**(谁/何时/何地)、**关系型**(A 与 B 什么关系)、**综述型**(总结某主题)。
- 每个查询标注 `mode`(local/global/hybrid),保证三模式覆盖均衡。

| # | 查询 | 期望召回实体 | ground truth |
|---|---|---|---|
| Q1 | `<中文事实问题>` | 实体A, 实体B | 实体命中 |
| Q2 | `<中文关系问题>` | 关系A-B | 关系命中 |
| Q3 | `<中文综述问题>` | 段落ID | 段落命中 |
| ... | (共 20~50 条) | ... | ... |

> ground truth 提前标注:每条查询标注 `期望实体集合` + `期望段落ID`。命中率 = 召回到期望项的查询数 / 总查询数。

### 4.5 数据隔离

- 每个基准用例运行前执行 `Neo4j MATCH (n) DETACH DELETE n` + `Qdrant 删除 3 个 collection`(或加前缀集合名),保证无跨轮污染。
- Qdrant collection 维度锁死 1024,切换 embedding 模型需重建(见 AGENTS.md 已知坑)。

---

## 5. 基准测试用例设计

### 5.1 L0 纯 JVM 基准

#### 用例 1:SemanticChunkerBench — 语义分块

**被测点**:`SemanticChunker.chunk(doc, 1200, 0.2)` 的分块循环、重叠回溯、语义断裂判断。
**要点**:LLM embedding 是瓶颈,需 **Mock LlmClient** 返回确定性伪向量(如 `hash(句子) → 归一化向量`),隔离纯计算耗时。

```java
// 骨架 (最终实现)
public class SemanticChunkerBench {
    // LlmClient 接口需可 mock (构造注入)
    private SemanticChunker chunker;

    void benchChunk_5KB()   { chunker.chunk(docSmall, 1200, 0.2); }
    void benchChunk_100KB() { chunker.chunk(docMedium, 1200, 0.2); }
    // 指标: chunks/s、单 chunk 均值 ms、句子 embedding 调用次数
}
```

#### 用例 2:RrfFusionBench — RRF 融合

**被测点**:`RrfFusionEngine.fuseEntities / fuseRelations`。
**输入**:构造 N 路(2~5 路)× M 个(10~100)Entity/Relation 列表,测量融合+排序耗时。

```java
void benchFuse_3routes_50each() {
    List<List<Entity>> routes = genRoutes(3, 50);   // 含重叠元素
    rrfFusion.fuseEntities(routes, 20);
}
```

#### 用例 3:TupleParserBench — LLM 输出解析

**被测点**:`GraphIndexer.parseTupleOutput`(私有,可通过反射或抽出工具类测试)。
**输入**:标准 Tuple、13 种损坏模式样本、超长输出(10K 字符)。

#### 用例 4:UtilsBench — 基础工具

`LightRAGUtils.cosineSimilarity`(1024 维 × 百万次)、`containsChinese`。

---

### 5.2 L1 存储基准

#### 用例 5:Neo4jStorageBench

| 场景 | 操作 | 数据量 | 指标 |
|---|---|---|---|
| upsert | `upsertEntity`(MERGE 追加) | 1000 实体 | ops/s |
| upsert+去重 | 同 name 重复写入 | 5000 次 | 追加合并耗时 |
| 全文检索 | `searchEntitiesFulltext` | 1000 实体 | p50/p95 |
| 邻居扩展 | `getNeighborEntities` | 500 节点 | 单跳耗时 |
| 候选过滤 | `filterEntityCandidates` | 500 候选 | p95 |

#### 用例 6:QdrantStorageBench

| 场景 | 操作 | 指标 |
|---|---|---|
| upsert | `upsertEntityVectors`(双向量) | ops/s |
| search | `searchEntities(name向量)` | p50/p95 |
| 预过滤对比 | 带 candidates filter vs 不带 | 延迟/召回差异 |

---

### 5.3 L2 核心链路基准

#### 用例 7:GraphIndexerBench — 索引吞吐 + 成本

**流程**:

```mermaid
flowchart LR
    A["读文档 M"] --> B["SemanticChunker.chunk"]
    B --> C["GraphIndexer.index"]
    C --> D["逐 chunk: upsertChunk → LLM提取 → Gleaning → upsert+embed"]
    D --> E["统计: 总耗时 / chunks / LLM调用 / token / 实体关系数"]
```

**输出指标**:docs/min、chunks/min、avg ms/chunk、input/output token、实体/关系密度。
**关键观察点**:Gleaning 触发率(多少 chunk 超过 `max-input-tokens=24000` 被跳过)。

#### 用例 8:RetrieverBench — 三模式延迟与命中率

```mermaid
flowchart TB
    Q["20 条中文查询"] --> K["extractKeywords"]
    K -->|local| L["实体向量检索 → 关系扩展 → 邻居"]
    K -->|global| G["关系向量检索 → 实体扩展 → 邻居"]
    K -->|hybrid| H["local + global + 全文 + 段落 → RRF"]
    L --> R["记录 p50/p95/p99 + 命中率"]
    G --> R
    H --> R
    R --> J["LLM-as-judge 四维度 win rate (对齐论文 §4.1)"]
    J --> J2["交替答案位置消除顺序偏差"]
```

**要点**:对同一查询集按模式 × 2 轮(冷/热)统计;每轮清空或保留图数据观察冷热差异。
**质量维度**:检索结果经 `AnswerGenerator` 出答案后,用 LLM-as-judge 对比各模式,算 Comprehensiveness/Diversity/Empowerment/Overall win rate。

#### 用例 9:AnswerGenBench — 生成延迟与截断

- 输入:RetrieverBench 的 `RetrieveResult`(实体/关系/段落)。
- 指标:`buildContext` 耗时、上下文实际字符 vs 预算 31500、二次截断命中率、LLM 生成耗时。
- **质量指标**:RAGAS 口径的 Faithfulness / Context Precision / Context Recall(可选用)。

---

### 5.4 L3 端到端基准

#### 用例 10:ImportE2EBench — 并发导入

- 通过 `POST /api/v1/rag/import` 并发提交 1/3/5 个文件,配合 `lightrag.concurrency.doc-parallelism=5`。
- 指标:并发成功率、队列排队时长、单文件总耗时。

#### 用例 11:QueryE2EBench — 并发查询

- 固定查询集并发打 `POST /api/v1/rag/query`(1/5/20 并发)。
- 指标:QPS、p50/p95/p99、失败率。

---

## 6. 工具选型与实现建议

### 6.1 选型结论

| 层级 | 工具 | 理由 |
|---|---|---|
| L0 | **JMH** + Mock | 纯计算,标准微基准,含 warmup/黑盒统计 |
| L1/L2 | **自定义 Runner**(JUnit 或 main) | 需 Spring 上下文 + 外部服务,不适合 JMH 全量 |
| L3 | **自定义 Runner** + HTTP 客户端 | 走真实 API |

> 当前 pom 无 JMH 依赖,需追加:
> ```xml
> <dependency>
>     <groupId>org.openjdk.jmh</groupId>
>     <artifactId>jmh-core</artifactId>
>     <version>1.37</version>
>     <scope>test</scope>
> </dependency>
> <dependency>
>     <groupId>org.openjdk.jmh</groupId>
>     <artifactId>jmh-generator-annprocess</artifactId>
>     <version>1.37</version>
>     <scope>test</scope>
> </dependency>
> ```

### 6.2 统一统计工具类(推荐骨架)

```java
@Slf4j
public final class BenchmarkStats {
    // 采样 List<Long> → mean/p50/p95/p99,输出 JSON 到 target/bench/{name}.json
    public static Stats collect(List<Long> samples) { ... }
    // log.info("[kxj: bench={} p50={}ms p95={}ms p99={}ms throughput={}/min]", ...);
}
```

### 6.3 报告产物

- 机器可读:`target/bench/*.json`(单轮原始采样)
- 汇总:`target/bench/report.md`(自动生成,含 mermaid 图)

---

## 7. 报告模板(mermaid)

### 7.1 检索延迟对比(bar)

```mermaid
xychart-beta
    title "Retriever p95 延迟对比 (ms)"
    x-axis ["local", "global", "hybrid"]
    y-axis "ms" 0 --> 4000
    bar [800, 950, 1600]
    line [700, 880, 1500]
```

### 7.2 索引成本瀑布(bar)

```mermaid
xychart-beta
    title "GraphIndexer 单文档耗时构成 (ms)"
    x-axis ["分块", "实体提取", "Gleaning", "embed", "Neo4j写入", "Qdrant写入"]
    y-axis "ms" 0 --> 60000
    bar [1200, 35000, 8000, 12000, 5000, 9000]
```

### 7.3 数据占比(pie)

```mermaid
pie title "Token 成本构成"
    "实体/关系提取" : 55
    "Gleaning 增量" : 15
    "embedding" : 20
    "关键词/其他" : 10
```

### 7.4 生成质量 win rate(bar,对齐论文 §4.1)

```mermaid
xychart-beta
    title "hybrid vs local 各维度 win rate (%)"
    x-axis ["Comprehensiveness", "Diversity", "Empowerment", "Overall"]
    y-axis "%" 0 --> 100
    bar [62, 68, 60, 65]
```

### 7.5 检索质量 Recall@k(bar)

```mermaid
xychart-beta
    title "各模式 Recall@10 (%)"
    x-axis ["local", "global", "hybrid"]
    y-axis "%" 0 --> 100
    bar [45, 40, 70]
```

---

## 8. 执行方式(已落地)

基准已落地在 `src/test/java/com/github/lightrag/benchmark/`:

```
benchmark/
├── BenchmarkStats.java      # 采样统计 + JSON 落盘 target/bench/*.json
├── BenchmarkReporter.java   # 汇总 → target/bench/report.md(含 mermaid)
├── BenchData.java           # 中文合成语料/查询生成(固定 seed 可复现)
├── BenchEnv.java            # Neo4j/Qdrant 连通性探测(供 @EnabledIf)
├── BenchReportGen.java      # 报告生成入口
├── l0/                      # 纯 JVM,CI 可跑
│   ├── L0BenchSuite.java    # 聚合入口
│   ├── UtilsBench.java      # L0-4
│   ├── RrfFusionBench.java  # L0-2
│   ├── TupleParserBench.java# L0-3 (反射)
│   └── SemanticChunkerBench.java  # L0-1 (Mock LLM)
├── l1/                      # 需 Neo4j/Qdrant
│   ├── Neo4jStorageBench.java
│   └── QdrantStorageBench.java
├── l2/                      # 需 LLM API
│   ├── GraphIndexerBench.java
│   ├── RetrieverBench.java
│   └── AnswerGenBench.java
└── l3/                      # 需全栈
    ├── ImportE2EBench.java
    └── QueryE2EBench.java
```

```bash
# 0. 准备中文语料 (背书: CRUD-RAG / DuReader_retrieval)
git clone https://github.com/IAAR-Shanghai/CRUD_RAG
#     → 将新闻文档转存到 benchmark/dataset/crud-rag/raw/,QA集转成 queries.json
# 或 合成语料 (兜底,已内置 BenchData.java 可生成)
node scripts/gen-corpus.mjs --size medium --lang zh --seed 42

# L0 纯 JVM (无需基础设施,CI 可跑)
mvn test -Dtest=L0BenchSuite
# 或单跑
mvn test -Dtest=UtilsBench,RrfFusionBench,TupleParserBench,SemanticChunkerBench

# L1 需先起存储 (Neo4j/Qdrant 未启动时 @EnabledIf 自动跳过)
docker-compose up -d
mvn test -Dtest=Neo4jStorageBench,QdrantStorageBench

# L2/L3 需配置 OPENAI_API_KEY (Neo4j+Qdrant 必须已启动)
export OPENAI_API_KEY=sk-xxx
mvn test -Dtest=GraphIndexerBench,RetrieverBench,AnswerGenBench,ImportE2EBench,QueryE2EBench

# 查看报告 (含 win rate / Recall@k mermaid 图)
cat target/bench/report.md
```

> 说明:
> - L1~L3 用 `@EnabledIf` SpEL 探测 `localhost:7687/6333` 连通性,服务未启动自动 skip,不影响 `mvn test` 整体。
> - L1~L3 注入采用 `@TestConstructor(autowireMode = ALL)` + `@RequiredArgsConstructor`(符合项目规范,无 `@Autowired`)。
> - 输出统一在 `target/bench/`,报告由 `BenchmarkReporter` 聚合所有 JSON 生成。

---

## 9. 测试清单总览(落地类名)

| 编号 | 类名 | 层级 | 依赖 | 核心指标 |
|---|---|---|---|---|
| 1 | SemanticChunkerBench | L0 | Mock LLM | chunks/s, ms/chunk |
| 2 | RrfFusionBench | L0 | 无 | 融合耗时 |
| 3 | TupleParserBench | L0 | 无 | 解析耗时/成功率 |
| 4 | UtilsBench | L0 | 无 | ops/s |
| 5 | Neo4jStorageBench | L1 | Neo4j | ops/s, p95 |
| 6 | QdrantStorageBench | L1 | Qdrant | ops/s, p95 |
| 7 | GraphIndexerBench | L2 | +LLM | docs/min, token, 实体/关系密度 |
| 8 | RetrieverBench | L2 | +图数据 | p50/p95/p99, 命中率, Recall@10 |
| 9 | AnswerGenBench | L2 | +检索结果 | 生成延迟, 截断率, 四维度 win rate |
| 10 | ImportE2EBench | L3 | 全栈 | 并发吞吐 |
| 11 | QueryE2EBench | L3 | 全栈 | QPS, p99 |

---

## 10. 注意事项与风险

1. **LLM 波动**:同一查询多轮差异大,至少跑 3 轮取中位数;标注模型版本与时间戳。
2. **Mock 边界**:L0 必须 Mock LLM(LlmClient 需支持构造注入);L2+ 用真实 API 但记录 token 成本。
3. **存储污染**:每轮前清理 Neo4j/Qdrant,否则 MERGE 去重导致数据失真。
4. **Qdrant 维度锁死**:collection 维度固定 1024,换 embedding 模型需重建。
5. **并发导入信号量**:`doc-parallelism=5`,压测并发上限需同步调整。
6. **规则约束**:基准代码遵守项目规范(`@RequiredArgsConstructor` + final、`log.info("[kxj: ...")`)。
7. **不进入常规 CI**:L1~L3 需要外部服务与 API Key,仅 L0 可入 CI。L1~L3 已用 `@EnabledIf` 探测端口,服务未启动自动 skip,不影响 `mvn test` 整体通过。
8. **LLM-as-judge 偏差控制**(对齐论文与 RAGAS 实践):judge 与生成用不同模型、交替答案位置、提示词含判定标准、多次运行平均。
9. **中文语料专用**:本方案所有语料限定中文,不得混入 UltraDomain(英文)等非中文数据,否则 `containsChinese` 语言判定与 embedding 检索失真。
10. **CRUD-RAG 版权与格式**:公开可下载,但需自行做文件格式转换(.json → FileParser 支持的 .txt/.md),并保留引用出处。
11. **L1/L2 数据依赖顺序**:RetrieverBench / AnswerGenBench 依赖图数据已索引,需先跑 GraphIndexerBench(或 ImportE2EBench)再跑检索类基准。
