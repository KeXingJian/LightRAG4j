package com.github.lightrag.model;

import lombok.Builder;
import lombok.Data;

import java.util.List;

/**
 * 查询关键词
 */
@Data
@Builder
public class Keywords {
    private List<String> highLevel;
    private List<String> lowLevel;
    private String rawQuery;
}
