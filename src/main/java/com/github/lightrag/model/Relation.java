package com.github.lightrag.model;

import lombok.Builder;
import lombok.Data;

import java.util.List;

/**
 * 知识图谱关系边
 */
@Data
@Builder
public class Relation {
    private String source;
    private String target;
    private String description;
    private List<String> keywords;
    private int strength;
    private List<String> sourceChunkIds;
}
