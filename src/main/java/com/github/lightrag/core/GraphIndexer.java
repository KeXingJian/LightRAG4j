package com.github.lightrag.core;


import com.github.lightrag.config.AppConfig;
import com.github.lightrag.llm.LlmClient;
import com.github.lightrag.model.Chunk;
import com.github.lightrag.model.Entity;
import com.github.lightrag.model.Relation;
import com.github.lightrag.prompt.Prompts;
import com.github.lightrag.storage.Neo4jGraphStorage;
import com.github.lightrag.storage.QdrantVectorStorage;
import com.github.lightrag.storage.VectorStorage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 基于图的文本索引器 - 对齐港大LightRAG原版
 * R(·)实体关系提取 + P(·)Profiling + D(·)去重 + 向量存储
 * 输出格式: Tuple（<|#|>分隔符）
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class GraphIndexer {

    private final LlmClient llm;
    private final SemanticChunker semanticChunker;
    private final Neo4jGraphStorage storage;
    private final VectorStorage vectorStorage;
    private final AppConfig.LightRagProperties props;

    private static final String DEFAULT_ENTITY_TYPES =
            "Person, Organization, Location, Event, Concept, Method, Content, Artifact";

    /**
     * 批量索引
     */
    public void index(List<Chunk> chunks) {
        long totalStart = System.currentTimeMillis();
        log.info("[kxj: 批量索引启动 - 共{}块]", chunks.size());
        int idx = 0;
        for (Chunk chunk : chunks) {
            long chunkStart = System.currentTimeMillis();
            //存储文本
            storage.upsertChunk(chunk);
            ExtractResult result = extractFromChunk(chunk);
            //将实体和概述写到neo4j + 段落向量索引
            storeExtractResult(chunk.getId(), result, chunk.getContent());
            log.info("[kxj: 单块索引完成 - chunk{}/{}, 耗时{}ms]", ++idx, chunks.size(), System.currentTimeMillis() - chunkStart);
        }

        log.info("[kxj: 批量索引完成 - 共{}块, 总耗时{}ms]", chunks.size(), System.currentTimeMillis() - totalStart);
    }

    /**
     * 从chunk提取实体/关系（Tuple格式解析，对齐港大原版 _process_extraction_result）
     * 支持增量Gleaning：首次提取后，带历史让LLM二次扫描查漏补缺
     */
    private ExtractResult extractFromChunk(Chunk chunk) {
        long start = System.currentTimeMillis();
        String language = containsChinese(chunk.getContent()) ? "Chinese" : "English";
        String prompt = Prompts.graphConstruct(chunk.getContent(), DEFAULT_ENTITY_TYPES, language);
        long llmStart = System.currentTimeMillis();
        String llmOutput = llm.complete(prompt);
        log.info("[kxj: chunk {} 首次LLM提取耗时{}ms]", chunk.getId(), System.currentTimeMillis() - llmStart);

        ExtractResult firstResult = parseTupleOutput(llmOutput, chunk.getId());
        log.info("[kxj: chunk {} 首次提取 - 实体{}个 关系{}个]", chunk.getId(),
                firstResult.entities().size(), firstResult.relations().size());

        // ---- Gleaning 增量提取: 查漏补缺 ----
        int maxInputTokens = props.getLlm().getExtract().getMaxInputTokens();
        String gleaningPrompt = Prompts.entityContinueExtraction(
                llmOutput, chunk.getContent(), DEFAULT_ENTITY_TYPES, language);

        // Token 安全守卫: 估算 gleaning prompt token 数 (chars/2 近似)
        int estimatedTokens = gleaningPrompt.length() / 2;
        if (estimatedTokens > maxInputTokens) {
            log.warn("[kxj: Gleaning跳过 chunk={} - 估算token({})超限({})]",
                    chunk.getId(), estimatedTokens, maxInputTokens);
            log.info("[kxj: chunk {} extractFromChunk总耗时{}ms(Gleaning跳过)]", chunk.getId(), System.currentTimeMillis() - start);
            return firstResult;
        }

        log.info("[kxj: Gleaning启动 chunk={} - 估算token={}]", chunk.getId(), estimatedTokens);
        llmStart = System.currentTimeMillis();
        String gleanOutput = llm.complete(gleaningPrompt);
        log.info("[kxj: chunk {} GleaningLLM耗时{}ms]", chunk.getId(), System.currentTimeMillis() - llmStart);
        ExtractResult gleanResult = parseTupleOutput(gleanOutput, chunk.getId());
        log.info("[kxj: chunk {} Gleaning提取 - 实体{}个 关系{}个]", chunk.getId(),
                gleanResult.entities().size(), gleanResult.relations().size());

        ExtractResult merged = mergeGleaningResult(firstResult, gleanResult);
        log.info("[kxj: chunk {} Gleaning合并 - 实体{}→{}个 关系{}→{}个]",
                chunk.getId(),
                firstResult.entities().size(), merged.entities().size(),
                firstResult.relations().size(), merged.relations().size());

        log.info("[kxj: chunk {} extractFromChunk总耗时{}ms]", chunk.getId(), System.currentTimeMillis() - start);
        return merged;
    }

    /**
     * Gleaning结果合并: 实体按name去重(描述长者为优)，关系按sorted(source,target)去重
     */
    private ExtractResult mergeGleaningResult(ExtractResult first, ExtractResult glean) {
        // 实体合并
        Map<String, Entity> entityMap = new LinkedHashMap<>();
        for (Entity e : first.entities()) {
            entityMap.put(e.getName(), e);
        }
        for (Entity ge : glean.entities()) {
            Entity existing = entityMap.get(ge.getName());
            if (existing == null) {
                entityMap.put(ge.getName(), ge);
            } else if (ge.getDescription().length() > existing.getDescription().length()) {
                entityMap.put(ge.getName(), ge);
            }
        }

        // 关系合并 (无向边)
        Map<String, Relation> relationMap = new LinkedHashMap<>();
        for (Relation r : first.relations()) {
            relationMap.put(relationMergeKey(r), r);
        }
        for (Relation gr : glean.relations()) {
            String key = relationMergeKey(gr);
            Relation existing = relationMap.get(key);
            if (existing == null) {
                relationMap.put(key, gr);
            } else if (gr.getDescription().length() > existing.getDescription().length()) {
                relationMap.put(key, gr);
            }
        }

        return new ExtractResult(new ArrayList<>(entityMap.values()), new ArrayList<>(relationMap.values()));
    }

    private static String relationMergeKey(Relation r) {
        String a = r.getSource();
        String b = r.getTarget();
        return a.compareTo(b) <= 0 ? a + "||" + b : b + "||" + a;
    }

    /**
     * 解析Tuple格式LLM输出为实体/关系列表
     */
    private ExtractResult parseTupleOutput(String llmOutput, String chunkId) {

        List<Entity> entities = new ArrayList<>();
        List<Relation> relations = new ArrayList<>();

        if (llmOutput == null || llmOutput.isBlank()) {
            log.warn("[kxj: chunk {} LLM返回为空]", chunkId);
            return new ExtractResult(entities, relations);
        }

        // 打印 AI 原始 Tuple 输出
        log.info("[kxj: chunk {} AI返回Tuple原始输出(前500字符)]:\n{}",
                chunkId, llmOutput.substring(0, Math.min(500, llmOutput.length())));

        int totalLines = 0;
        int entityLines = 0;
        int relationLines = 0;
        int skippedLines = 0;

        try {
            // 按换行符和完成标记拆分记录
            List<String> records = splitByMultiMarkers(llmOutput,
                    List.of("\n", Prompts.COMPLETION_DELIMITER, Prompts.COMPLETION_DELIMITER.toLowerCase()));

            // 修复LLM可能错误地将 <|#|> 作为记录分隔符的情况
            List<String> fixedRecords = new ArrayList<>();
            for (String record : records) {
                record = record.strip();
                if (record.isEmpty()) continue;

                // 按 entity<|#|> 拆分
                List<String> entitySplits = splitByMultiMarkers(record,
                        List.of(Prompts.TUPLE_DELIMITER + "entity" + Prompts.TUPLE_DELIMITER));
                for (String es : entitySplits) {
                    if (!es.startsWith("entity") && !es.startsWith("relation") && !es.startsWith("relationship")) {
                        es = "entity" + Prompts.TUPLE_DELIMITER + es;
                    }
                    // 按 relation<|#|> / relationship<|#|> 拆分
                    List<String> erSplits = splitByMultiMarkers(es,
                            List.of(Prompts.TUPLE_DELIMITER + "relationship" + Prompts.TUPLE_DELIMITER,
                                    Prompts.TUPLE_DELIMITER + "relation" + Prompts.TUPLE_DELIMITER));
                    for (String ers : erSplits) {
                        if (!ers.startsWith("entity") && !ers.startsWith("relation") && !ers.startsWith("relationship")) {
                            ers = "relation" + Prompts.TUPLE_DELIMITER + ers;
                        }
                        fixedRecords.add(ers);
                    }
                }
            }

            if (fixedRecords.size() != records.size()) {
                log.warn("[kxj: chunk {} LLM输出格式异常 - 将tuple分隔符用作记录分隔符, 修复前{}行→修复后{}行]",
                        chunkId, records.size(), fixedRecords.size());
            }

            // 逐记录解析
            String delimiterCore = Prompts.TUPLE_DELIMITER.substring(2, Prompts.TUPLE_DELIMITER.length() - 2); // "#"
            for (String record : fixedRecords) {
                record = record.strip();
                if (record.isEmpty()) continue;
                totalLines++;

                // 修复分隔符损坏
                String originalRecord = record;
                record = fixTupleDelimiterCorruption(record, delimiterCore);
                record = fixTupleDelimiterCorruption(record, delimiterCore.toLowerCase());
                if (!originalRecord.equals(record)) {
                    log.info("[kxj: chunk {} 分隔符修复: {} → {}]", chunkId, originalRecord, record);
                }

                // 按 <|#|> 拆分字段
                List<String> attrs = splitByMultiMarkers(record, List.of(Prompts.TUPLE_DELIMITER));

                if (attrs.isEmpty()) {
                    skippedLines++;
                    continue;
                }

                String recordType = attrs.getFirst().strip();

                if (recordType.equals("entity") && attrs.size() >= 4) {
                    Entity e = handleEntityExtraction(attrs, chunkId);
                    if (e != null) {
                        entities.add(e);
                        entityLines++;
                    } else {
                        skippedLines++;
                    }
                } else if ((recordType.equals("relation") || recordType.equals("relationship")) && attrs.size() >= 5) {
                    Relation r = handleRelationExtraction(attrs, chunkId);
                    if (r != null) {
                        relations.add(r);
                        relationLines++;
                    } else {
                        skippedLines++;
                    }
                } else {
                    log.info("[kxj: chunk {} 跳过异常行 type={} fields={} content={}]",
                            chunkId, recordType, attrs.size(), record.substring(0, Math.min(100, record.length())));
                    skippedLines++;
                }
            }

        } catch (Exception e) {
            log.warn("[kxj: Tuple解析异常 chunk={}, error={}, output前200字符={}]",
                    chunkId, e.getMessage(),
                    llmOutput.substring(0, Math.min(200, llmOutput.length())));
        }

        log.info("[kxj: chunk {} 解析统计 - 总行:{} entity:{} relation:{} 跳过:{} → 实体{}个 关系{}个]",
                chunkId, totalLines, entityLines, relationLines, skippedLines, entities.size(), relations.size());
        return new ExtractResult(entities, relations);
    }

    /**
     * 解析实体记录: [entity, name, type, description]
     */
    private Entity handleEntityExtraction(List<String> attrs, String chunkId) {
        try {
            String name = sanitizeText(attrs.get(1));
            String type = sanitizeText(attrs.get(2));
            String desc = sanitizeText(attrs.get(3));

            if (name.isEmpty() || desc.isEmpty()) return null;

            type = type.replace(" ", "").toLowerCase();
            if (type.isEmpty() || containsInvalidChars(type)) type = "other";

            return Entity.builder()
                    .name(name)
                    .type(type)
                    .description(desc)
                    .sourceChunkIds(List.of(chunkId))
                    .build();
        } catch (Exception e) {
            log.warn("[kxj: 实体解析异常 attrs={}]", attrs, e);
            return null;
        }
    }

    /**
     * 解析关系记录: [relation, source, target, keywords, description]
     */
    private Relation handleRelationExtraction(List<String> attrs, String chunkId) {
        try {
            String source = sanitizeText(attrs.get(1));
            String target = sanitizeText(attrs.get(2));
            String keywords = sanitizeText(attrs.get(3));
            String desc = sanitizeText(attrs.get(4));

            if (source.isEmpty() || target.isEmpty() || desc.isEmpty()) return null;
            if (source.equals(target)) return null;

            keywords = keywords.replace("，", ",");
            List<String> keywordList = Arrays.stream(keywords.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .collect(Collectors.toList());

            return Relation.builder()
                    .source(source)
                    .target(target)
                    .description(desc)
                    .keywords(keywordList)
                    .strength(1)
                    .sourceChunkIds(List.of(chunkId))
                    .build();
        } catch (Exception e) {
            log.warn("[kxj: 关系解析异常 attrs={}]", attrs, e);
            return null;
        }
    }

    /**
     * 修复LLM输出中各种形式的 tuple_delimiter 损坏 —— 对齐港大 fix_tuple_delimiter_corruption
     */
    String fixTupleDelimiterCorruption(String record, String delimiterCore) {
        if (record == null || delimiterCore == null) return record;

        String esc = Pattern.quote(delimiterCore);

        // <|##|> -> <|#|>, <|#||#|> -> <|#|>
        record = record.replaceAll("<\\|" + esc + "\\|*?" + esc + "\\|>", Prompts.TUPLE_DELIMITER);
        // <|\#|> -> <|#|>
        record = record.replaceAll("<\\|\\\\" + esc + "\\|>", Prompts.TUPLE_DELIMITER);
        // <|> -> <|#|>, <||> -> <|#|>
        record = record.replaceAll("<\\|+>", Prompts.TUPLE_DELIMITER);
        // <X|#|> or <|#|Y> or <X|#|Y> -> <|#|>
        record = record.replaceAll("<.?\\|" + esc + "\\|.?>", Prompts.TUPLE_DELIMITER);
        // <#> or <#|> or <|#> -> <|#|>
        record = record.replaceAll("<\\|?" + esc + "\\|?>", Prompts.TUPLE_DELIMITER);
        // <X#|> or <|#X> -> <|#|>
        record = record.replaceAll("<[^|]" + esc + "\\|>|<\\|" + esc + "[^|]>", Prompts.TUPLE_DELIMITER);
        // <|#| -> <|#|> (missing closing >)
        record = record.replaceAll("<\\|" + esc + "\\|+(?!>)", Prompts.TUPLE_DELIMITER);
        // <|#: -> <|#|>
        record = record.replaceAll("<\\|" + esc + ":(?!>)", Prompts.TUPLE_DELIMITER);
        // <||#> -> <|#|>
        record = record.replaceAll("<\\|+" + esc + ">", Prompts.TUPLE_DELIMITER);
        // |#|> -> <|#|> (missing opening <)
        record = record.replaceAll("(?<!<)\\|" + esc + "\\|>", Prompts.TUPLE_DELIMITER);
        // <|#|>| -> <|#|>
        record = record.replaceAll("<\\|" + esc + "\\|>\\|", Prompts.TUPLE_DELIMITER);
        // ||#|| -> <|#|>
        record = record.replaceAll("\\|\\|" + esc + "\\|\\|", Prompts.TUPLE_DELIMITER);

        return record;
    }

    /**
     * 按多个标记拆分字符串 —— 对齐港大 split_string_by_multi_markers
     */
    List<String> splitByMultiMarkers(String content, List<String> markers) {
        if (markers == null || markers.isEmpty()) return List.of(content);
        if (content == null) return List.of("");

        String regex = markers.stream()
                .map(Pattern::quote)
                .collect(Collectors.joining("|"));

        return Arrays.stream(content.split(regex))
                .map(String::strip)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toList());
    }

    private void storeExtractResult(String chunkId, ExtractResult result, String chunkContent) {
        long totalStart = System.currentTimeMillis();

        long entityStart = System.currentTimeMillis();
        for (Entity e : result.entities) {
            storage.upsertEntity(e);
            storage.linkChunkToEntity(chunkId, e.getName());
            // 多向量: name + description
            List<Float> nameVec = llm.embed(e.getName());
            List<Float> descVec = llm.embed(e.getDescription());
            vectorStorage.upsertEntityVectors(e.getName(),
                    java.util.Map.of(
                            QdrantVectorStorage.VECTOR_NAME, nameVec,
                            QdrantVectorStorage.VECTOR_DESCRIPTION, descVec
                    ));
        }
        log.info("[kxj: chunk {} 实体存储耗时{}ms, 实体数={}]", chunkId, System.currentTimeMillis() - entityStart, result.entities.size());

        long relationStart = System.currentTimeMillis();
        for (Relation r : result.relations) {
            storage.upsertRelation(r);
            // 多向量: keywords + description
            String kwText = String.join(" ", r.getKeywords());
            List<Float> kwVec = llm.embed(kwText);
            List<Float> descVec = llm.embed(r.getDescription());
            vectorStorage.upsertRelationVectors(r.getSource(), r.getTarget(),
                    java.util.Map.of(
                            QdrantVectorStorage.VECTOR_KEYWORDS, kwVec,
                            QdrantVectorStorage.VECTOR_DESCRIPTION, descVec
                    ));

        }
        log.info("[kxj: chunk {} 关系存储耗时{}ms, 关系数={}]", chunkId, System.currentTimeMillis() - relationStart, result.relations.size());

        // ---- 段落级向量索引 ----
        long passageStart = System.currentTimeMillis();
        int maxPassages = props.getSemantic().getPassageLevel().getMaxPassagesPerChunk();
        List<String> passages = semanticChunker.splitIntoPassages(chunkContent, maxPassages);
        for (int i = 0; i < passages.size(); i++) {
            String text = passages.get(i);
            List<Float> vec = llm.embed(text);
            vectorStorage.upsertPassage(chunkId, i, text, vec);
        }
        log.info("[kxj: chunk {} 段落索引完成 - {}个段落, 耗时{}ms]", chunkId, passages.size(), System.currentTimeMillis() - passageStart);

        log.info("[kxj: chunk {} storeExtractResult总耗时{}ms]", chunkId, System.currentTimeMillis() - totalStart);
    }

    private String sanitizeText(String text) {
        if (text == null) return "";
        text = text.strip();
        // 去除首尾引号
        while ((text.startsWith("\"") && text.endsWith("\"")) ||
                (text.startsWith("'") && text.endsWith("'"))) {
            text = text.substring(1, text.length() - 1).strip();
        }
        return text;
    }

    private boolean containsInvalidChars(String text) {
        return text.contains("'") || text.contains("(") || text.contains(")") ||
                text.contains("<") || text.contains(">") || text.contains("|") ||
                text.contains("/") || text.contains("\\");
    }

    private boolean containsChinese(String text) {
        for (char c : text.toCharArray()) {
            if (Character.UnicodeBlock.of(c) == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS ||
                    Character.UnicodeBlock.of(c) == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A) {
                return true;
            }
        }
        return false;
    }

    private record ExtractResult(List<Entity> entities, List<Relation> relations) {
    }
}
