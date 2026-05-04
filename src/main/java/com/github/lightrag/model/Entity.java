package com.github.lightrag.model;

import lombok.Builder;
import lombok.Data;

import java.util.List;

/**
 * 知识图谱实体节点
 */
@Data
@Builder
public class Entity {
    private String name;
    private String type;
    private String description;
    private List<String> sourceChunkIds;
}
