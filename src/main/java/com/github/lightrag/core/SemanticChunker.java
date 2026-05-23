package com.github.lightrag.core;

import com.github.lightrag.llm.LlmClient;
import com.github.lightrag.model.Chunk;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.*;

import static com.github.lightrag.utils.LightRAGUtils.buildChunk;
import static com.github.lightrag.utils.LightRAGUtils.cosineSimilarity;

/**
 * 语义感知分块器 - 基于 embedding 相似度检测语义边界
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SemanticChunker {

    private final LlmClient llm;

    private static final double SEMANTIC_THRESHOLD = 0.72;

    public List<Chunk> chunk(String document, int maxChunkSize, double overlapRatio) {
        long totalStart = System.currentTimeMillis();
        if (document == null || document.isBlank()) {
            return List.of();
        }

        String[] sentences = document.split("(?<=。)|(?<=\\.\\s)|(?<=！)|(?<=？)|(?<=\\r?\\n\\r?\\n)");
        if (sentences.length <= 1) {
            return List.of(buildChunk(document.trim()));
        }

        log.info("[kxj: SemanticChunker - 句子数:{}, maxChunkSize:{}]", sentences.length, maxChunkSize);

        // 过滤空句子
        List<String> validSentences = Arrays.stream(sentences)
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();

        if (validSentences.size() <= 1) {
            return List.of(buildChunk(document.trim()));
        }

        // 预计算所有句子的 embedding（批处理减少 LLM 调用）
        List<List<Float>> embeddings = embed(validSentences);

        List<Chunk> chunks = new ArrayList<>();
        StringBuilder current = new StringBuilder(validSentences.getFirst());

        int overlapSize = (int) (maxChunkSize * overlapRatio);

        for (int i = 1; i < validSentences.size(); i++) {
            double sim = cosineSimilarity(embeddings.get(i - 1), embeddings.get(i));
            boolean overSize = current.length() + validSentences.get(i).length() > maxChunkSize;
            boolean semanticBreak = sim < SEMANTIC_THRESHOLD && current.length() > maxChunkSize * 0.3;

            if (overSize || semanticBreak) {
                chunks.add(buildChunk(current.toString().trim()));
                // 重叠区域：从当前 chunk 末尾回溯 overlapSize
                if (overlapSize > 0 && current.length() > overlapSize) {
                    current = new StringBuilder(current.substring(current.length() - overlapSize));
                } else {
                    current = new StringBuilder();
                }
                current.append(validSentences.get(i));
            } else {
                current.append(validSentences.get(i));
            }
        }

        if (!current.isEmpty()) {
            String lastChunk = current.toString().trim();
            if (chunks.isEmpty() || !lastChunk.equals(chunks.getLast().getContent())) {
                chunks.add(buildChunk(lastChunk));
            }
        }

        log.info("[kxj: SemanticChunker - 语义分块完成, 共{}块, 总耗时{}ms]", chunks.size(), System.currentTimeMillis() - totalStart);
        return chunks;
    }

    private List<List<Float>> embed(List<String> texts) {
        long start = System.currentTimeMillis();
        List<List<Float>> allEmbeddings = new ArrayList<>();
        texts.forEach(text -> allEmbeddings.add(llm.embed(text)));
        log.info("[kxj: SemanticChunker embed - 句子数:{}, 串行耗时{}ms]", texts.size(), System.currentTimeMillis() - start);
        return allEmbeddings;
    }


    /**
     * 将 Chunk 内容切分为语义段落 (Passage)，用于段落级向量检索
     */
    public List<String> splitIntoPassages(String content, int maxPassages) {
        long start = System.currentTimeMillis();
        if (content == null || content.isBlank()) {
            return List.of();
        }
        String[] sentences = content.split("(?<=。)|(?<=\\.\\s)|(?<=！)|(?<=？)|(?<=\\r?\\n\\r?\\n)");
        List<String> validSentences = Arrays.stream(sentences)
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();

        if (validSentences.size() <= 1 || validSentences.size() <= maxPassages) {
            return List.of(content);
        }

        // 预计算 embedding
        List<List<Float>> embeddings = embed(validSentences);

        // 按语义相似度合并句子，形成 maxPassages 个段落
        List<String> passages = new ArrayList<>();
        int sentencesPerPassage = Math.max(1, validSentences.size() / maxPassages);

        StringBuilder current = new StringBuilder();
        for (int i = 0; i < validSentences.size(); i++) {
            current.append(validSentences.get(i));
            // 每 sentencesPerPassage 个句子切一个段落，或语义断裂时切分
            boolean shouldSplit = (i + 1) % sentencesPerPassage == 0;
            if (i > 0 && i < validSentences.size() - 1) {
                double sim = cosineSimilarity(embeddings.get(i), embeddings.get(i + 1));
                if (sim < SEMANTIC_THRESHOLD) {
                    shouldSplit = true;
                }
            }
            if (shouldSplit || i == validSentences.size() - 1) {
                passages.add(current.toString().trim());
                current = new StringBuilder();
            }
        }
        if (!current.isEmpty()) {
            passages.add(current.toString().trim());
        }
        // 限制最大段落数
        if (passages.size() > maxPassages) {
            passages = passages.subList(0, maxPassages);
        }
        log.info("[kxj: SemanticChunker splitIntoPassages - 段落数:{}, 耗时{}ms]", passages.size(), System.currentTimeMillis() - start);
        return passages;
    }

}
