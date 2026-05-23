package com.github.lightrag.model;

import lombok.Builder;
import lombok.Data;

/**
 * 段落级检索结果 - Chunk 内最相关的语义子段落
 */
@Data
@Builder
public class PassageResult {
    private String chunkId;
    private int passageIndex;
    private String text;
    private double score;
}
