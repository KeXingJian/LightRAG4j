package com.github.lightrag.service;

import lombok.extern.slf4j.Slf4j;
import org.apache.poi.hwpf.HWPFDocument;
import org.apache.poi.hwpf.extractor.WordExtractor;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

@Slf4j
@Component
public class FileParser {

    public String parse(byte[] bytes, String originalFilename) throws IOException {
        String ext = getExtension(originalFilename);
        log.info("[kxj: 解析字节数组 - name={}, size={}, type={}]", originalFilename, bytes.length, ext);

        return switch (ext) {
            case "txt" -> new String(bytes, StandardCharsets.UTF_8);
            case "md" -> cleanMarkdown(new String(bytes, StandardCharsets.UTF_8));
            case "doc" -> parseDoc(bytes);
            default -> throw new IllegalArgumentException("[kxj: 不支持的文件类型: " + ext + ", 仅支持 .txt .doc .md]");
        };
    }

    private String parseDoc(byte[] bytes) throws IOException {
        try (var input = new java.io.ByteArrayInputStream(bytes);
             var doc = new HWPFDocument(input);
             var extractor = new WordExtractor(doc)) {
            return extractor.getText();
        }
    }

    private String getExtension(String filename) {
        int dot = filename.lastIndexOf('.');
        if (dot < 0) throw new IllegalArgumentException("[kxj: 文件无扩展名: " + filename + "]");
        return filename.substring(dot + 1).toLowerCase();
    }

    private String cleanMarkdown(String text) {
        log.info("[kxj: Markdown文本清洗]");
        String cleaned = text;
        // 代码块
        cleaned = cleaned.replaceAll("```[\\s\\S]*?```", "");
        // 行内代码
        cleaned = cleaned.replaceAll("`[^`]*`", "");
        // 图片
        cleaned = cleaned.replaceAll("!\\[[^\\]]*\\]\\([^)]*\\)", "");
        // 链接: 只保留文本
        cleaned = java.util.regex.Pattern.compile("\\[([^\\]]*)\\]\\([^)]*\\)")
                .matcher(cleaned).replaceAll("$1");
        // 粗体
        cleaned = java.util.regex.Pattern.compile("\\*\\*(.*?)\\*\\*|__(.*?)__")
                .matcher(cleaned).replaceAll("$1$2");
        // 斜体
        cleaned = java.util.regex.Pattern.compile("\\*(.*?)\\*|_(.*?)_")
                .matcher(cleaned).replaceAll("$1$2");
        // 标题标记
        cleaned = java.util.regex.Pattern.compile("^#{1,6}\\s+", java.util.regex.Pattern.MULTILINE)
                .matcher(cleaned).replaceAll("");
        // 无序列表
        cleaned = java.util.regex.Pattern.compile("^[\\s]*[-*+]\\s+", java.util.regex.Pattern.MULTILINE)
                .matcher(cleaned).replaceAll("");
        // 有序列表
        cleaned = java.util.regex.Pattern.compile("^[\\s]*\\d+\\.\\s+", java.util.regex.Pattern.MULTILINE)
                .matcher(cleaned).replaceAll("");
        // 引用
        cleaned = java.util.regex.Pattern.compile("^>\\s*", java.util.regex.Pattern.MULTILINE)
                .matcher(cleaned).replaceAll("");
        // 水平线
        cleaned = java.util.regex.Pattern.compile("^[-*=_]{3,}\\s*$", java.util.regex.Pattern.MULTILINE)
                .matcher(cleaned).replaceAll("");
        // 多余空行
        cleaned = cleaned.replaceAll("\\n\\s*\\n", "\\n\\n");
        return cleaned.trim();
    }
}