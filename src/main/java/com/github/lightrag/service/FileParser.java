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

    public String parse(Path file) throws IOException {
        String fileName = file.getFileName().toString();
        String ext = getExtension(fileName);
        log.info("[kxj: 解析本地文件 - name={}, type={}]", fileName, ext);
        return switch (ext) {
            case "txt", "md" -> Files.readString(file, StandardCharsets.UTF_8);
            case "doc" -> parseDocFile(file);
            default -> throw new IllegalArgumentException("[kxj: 不支持的文件类型: " + ext + ", 仅支持 .txt .doc .md]");
        };
    }

    public String parse(MultipartFile file) throws IOException {
        String originalFilename = file.getOriginalFilename();
        if (originalFilename == null) {
            throw new IllegalArgumentException("[kxj: 文件名不能为空]");
        }

        String ext = getExtension(originalFilename);
        log.info("[kxj: 解析文件 - name={}, size={}, type={}]", originalFilename, file.getSize(), ext);

        return switch (ext) {
            case "txt", "md" -> parseText(file);
            case "doc" -> parseDoc(file);
            default -> throw new IllegalArgumentException("[kxj: 不支持的文件类型: " + ext + ", 仅支持 .txt .doc .md]");
        };
    }

    private String parseDocFile(Path file) throws IOException {
        try (var input = Files.newInputStream(file);
             var doc = new HWPFDocument(input);
             var extractor = new WordExtractor(doc)) {
            return extractor.getText();
        }
    }

    private String parseText(MultipartFile file) throws IOException {
        return new String(file.getBytes(), StandardCharsets.UTF_8);
    }

    private String parseDoc(MultipartFile file) throws IOException {
        try (var input = file.getInputStream();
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
}