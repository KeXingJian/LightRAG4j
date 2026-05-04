package com.github.lightrag.model;

import lombok.Builder;
import lombok.Data;

/**
 * 缓存条目 — 对齐港大LightRAG原版 CacheData
 */
@Data
@Builder
public class CacheEntry {
    private String argsHash;
    private String content;
    private String prompt;
    private String mode;
    private String cacheType;
    private String chunkId;
}
