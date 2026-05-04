package com.github.lightrag.model;

import lombok.Builder;
import lombok.Data;

/**
 * 文本块
 */
@Data
@Builder
public class Chunk {
    private String id;
    private String content;
}
