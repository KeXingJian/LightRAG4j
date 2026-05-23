package com.github.lightrag.utils;

import com.github.lightrag.model.Chunk;

import java.util.List;
import java.util.UUID;

public class LightRAGUtils {
    public static Chunk buildChunk(String content) {
        return Chunk.builder()
                .id(UUID.randomUUID().toString())
                .content(content)
                .build();
    }

    public static double cosineSimilarity(List<Float> a, List<Float> b) {
        if (a == null || b == null || a.isEmpty() || b.isEmpty()) {
            return 0.0;
        }
        double dot = 0.0;
        double normA = 0.0;
        double normB = 0.0;
        int minLen = Math.min(a.size(), b.size());
        for (int i = 0; i < minLen; i++) {
            float va = a.get(i);
            float vb = b.get(i);
            dot += va * vb;
            normA += va * va;
            normB += vb * vb;
        }
        if (normA == 0.0 || normB == 0.0) {
            return 0.0;
        }
        return dot / (Math.sqrt(normA) * Math.sqrt(normB));
    }

    public static boolean containsChinese(String text) {
        for (char c : text.toCharArray()) {
            if (Character.UnicodeBlock.of(c) == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS ||
                    Character.UnicodeBlock.of(c) == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A) {
                return true;
            }
        }
        return false;
    }

}
