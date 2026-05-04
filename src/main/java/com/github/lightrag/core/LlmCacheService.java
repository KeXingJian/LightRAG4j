package com.github.lightrag.core;

import com.github.lightrag.config.AppConfig;
import com.github.lightrag.llm.LlmClient;
import com.github.lightrag.model.CacheEntry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.concurrent.ConcurrentHashMap;

/**
 * LLM缓存服务 — 对齐港大LightRAG原版 use_llm_func_with_cache / handle_cache / save_to_cache
 * <p>
 * 缓存策略: 以 mode:cacheType:MD5(prompt) 为key缓存LLM调用结果，
 * 支持extract(实体提取)和keywords(关键词提取)两种缓存类型。
 */
@Slf4j
@Component
public class LlmCacheService {

    private final LlmClient llm;
    private final AppConfig.LightRagProperties props;
    private final ConcurrentHashMap<String, CacheEntry> store = new ConcurrentHashMap<>();

    public LlmCacheService(LlmClient llm, AppConfig.LightRagProperties props) {
        this.llm = llm;
        this.props = props;
        log.info("[kxj: LLM缓存初始化 - ConcurrentHashMap 内存缓存]");
    }

    /**
     * 带缓存的LLM complete调用
     *
     * @param prompt    LLM提示词
     * @param mode      缓存模式 ("default"=提取阶段, 查询阶段可为 "local"/"global"/"hybrid"/"mix")
     * @param cacheType 缓存类型 ("extract" | "keywords" | "query")
     * @param chunkId   关联的chunk ID（提取阶段有效）
     * @return LLM返回内容
     */
    public String completeWithCache(String prompt, String mode, String cacheType, String chunkId) {
        boolean cacheEnabled = "default".equals(mode)
                ? props.getCache().isEnableForExtract()
                : props.getCache().isEnabled();

        if (!cacheEnabled) {
            log.debug("[kxj: 缓存已禁用 mode={} cacheType={}]", mode, cacheType);
            return llm.complete(prompt);
        }

        String argsHash = computeArgsHash(prompt);
        String cacheKey = generateCacheKey(mode, cacheType, argsHash);

        CacheEntry cached = store.get(cacheKey);
        if (cached != null) {
            log.info("[kxj: 缓存命中 mode={} cacheType={} chunkId={}]", mode, cacheType, chunkId);
            return cached.getContent();
        }

        log.info("[kxj: 缓存未命中,调用LLM mode={} cacheType={} chunkId={}]", mode, cacheType, chunkId);
        String content = llm.complete(prompt);

        if (content != null && !content.isEmpty()) {
            CacheEntry entry = CacheEntry.builder()
                    .argsHash(argsHash)
                    .content(content)
                    .prompt(prompt)
                    .mode(mode)
                    .cacheType(cacheType)
                    .chunkId(chunkId)
                    .build();
            store.put(cacheKey, entry);
            log.info("[kxj: 缓存写入成功 key={}]", cacheKey);
        }

        return content;
    }

    private String generateCacheKey(String mode, String cacheType, String hashValue) {
        return mode + ":" + cacheType + ":" + hashValue;
    }

    private String computeArgsHash(String args) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] digest = md.digest(args.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("MD5算法不可用", e);
        }
    }

    /**
     * 清空所有缓存
     */
    public void clearCache() {
        int count = store.size();
        store.clear();
        log.info("[kxj: 清空LLM缓存 - 共{}条]", count);
    }

    ConcurrentHashMap<String, CacheEntry> store() {
        return store;
    }
}
