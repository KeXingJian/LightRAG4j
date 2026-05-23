package com.github.lightrag.core;

import com.github.lightrag.config.AppConfig;
import com.github.lightrag.llm.LlmClient;
import com.github.lightrag.model.Chunk;
import com.github.lightrag.model.Entity;
import com.github.lightrag.model.Relation;
import com.github.lightrag.model.RetrieveResult;
import com.github.lightrag.prompt.Prompts;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.List;
import java.util.Set;


@Slf4j
@Component
@RequiredArgsConstructor
public class AnswerGenerator {

    private static final double CHARS_PER_TOKEN_ZH = 1.5;
    private static final double CONTEXT_TOKEN_RATIO = 0.75;

    private final LlmClient llm;
    private final AppConfig.LightRagProperties props;

    public String generate(String query, RetrieveResult result) {
        int maxContextTokens = props.getLlm().getMaxContextTokens();
        int contextTokenBudget = (int) (maxContextTokens * CONTEXT_TOKEN_RATIO);
        int contextCharBudget = (int) (contextTokenBudget * CHARS_PER_TOKEN_ZH);
        log.info("[kxj: 答案生成 - 上下文token预算={}, 字符预算={}]", contextTokenBudget, contextCharBudget);

        String context = buildContext(result, contextCharBudget);
        log.info("[kxj: 构建上下文 {} ]", context);
        log.info("[kxj: 构建上下文长度 {} 字符]", context.length());

        String prompt = Prompts.answerGenerate(query, context);
        int estimatedPromptTokens = (int) (prompt.length() / CHARS_PER_TOKEN_ZH);
        log.info("[kxj: 提示词预估token={}, 查询={}]", estimatedPromptTokens, query);

        if (estimatedPromptTokens > maxContextTokens) {
            log.warn("[kxj: 提示词({})仍超过模型上下文上限({}), 尝试进一步截断]", estimatedPromptTokens, maxContextTokens);
            context = context.substring(0, Math.max(1000, (int) ((maxContextTokens - prompt.length() / CHARS_PER_TOKEN_ZH) * CHARS_PER_TOKEN_ZH)));
            prompt = Prompts.answerGenerate(query, context);
        }

        String answer = llm.complete(prompt);
        log.info("[kxj: 答案生成完成]");
        return answer;
    }

    private String buildContext(RetrieveResult result, int charBudget) {
        StringBuilder sb = new StringBuilder();
        int remaining = charBudget;

        // Entities
        sb.append("-----Entities-----\n");
        for (Entity e : result.getEntities()) {
            String line = e.getName() + ". " + e.getDescription() + "\n";
            if (remaining - line.length() < 0) break;
            sb.append(line);
            remaining -= line.length();
        }

        // Relations
        sb.append("\n-----Relationships-----\n");
        for (Relation r : result.getRelations()) {
            String line = r.getSource() + ", " + r.getTarget() + ", " + r.getDescription() + "\n";
            if (remaining - line.length() < 0) break;
            sb.append(line);
            remaining -= line.length();
        }

        // Sources (段落级原文优先，信息密度更高)
        sb.append("\n-----Sources-----\n");
        List<com.github.lightrag.model.PassageResult> passages = result.getPassages();
        if (passages != null && !passages.isEmpty()) {
            // 段落级上下文: 只返回最相关的子段落
            Set<String> seenChunkIds = new HashSet<>();
            for (com.github.lightrag.model.PassageResult pr : passages) {
                String line = "[" + pr.getChunkId() + "] " + pr.getText() + "\n";
                if (remaining - line.length() < 0) {
                    if (remaining > 100) {
                        sb.append(line, 0, remaining).append("...\n");
                    }
                    break;
                }
                sb.append(line);
                remaining -= line.length();
                seenChunkIds.add(pr.getChunkId());
            }
            // 段落不够的，用整 Chunk 补充
            for (Chunk c : result.getChunks()) {
                if (seenChunkIds.contains(c.getId())) continue;
                String content = c.getContent();
                if (remaining - content.length() - 1 < 0) {
                    if (remaining > 100) {
                        sb.append(content, 0, remaining).append("...\n");
                    }
                    break;
                }
                sb.append(content).append("\n");
                remaining -= content.length() + 1;
            }
        } else {
            // 回退到整 Chunk 上下文
            for (Chunk c : result.getChunks()) {
                String content = c.getContent();
                if (remaining - content.length() - 1 < 0) {
                    if (remaining > 100) {
                        sb.append(content, 0, remaining).append("...\n");
                    }
                    break;
                }
                sb.append(content).append("\n");
                remaining -= content.length() + 1;
            }
        }

        log.info("[kxj: 上下文截断 - 实体/关系/原文已按优先级截断至约{}字符]", charBudget);
        return sb.toString();
    }
}