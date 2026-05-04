package com.github.lightrag.model.dto;

import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class ImportResult {
    private String fileName;
    private boolean success;
    private String error;
    private int chunkCount;
}