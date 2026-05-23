package com.github.lightrag.model;

import lombok.Builder;
import lombok.Data;

import java.util.List;

/**
 * 检索结果
 */
@Data
@Builder
public class RetrieveResult {
    private List<Entity> entities;
    private List<Relation> relations;
    private List<Chunk> chunks;
    private List<PassageResult> passages;
}
