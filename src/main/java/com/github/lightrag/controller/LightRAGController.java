package com.github.lightrag.controller;

import com.github.lightrag.model.Document;
import com.github.lightrag.model.Message;
import com.github.lightrag.model.R;
import com.github.lightrag.service.DocumentService;
import com.github.lightrag.service.LightRAGService;
import com.github.lightrag.service.MessageService;
import com.github.lightrag.service.MinioStorageService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.*;

@Slf4j
@RestController
@RequestMapping("/api/v1/rag")
@RequiredArgsConstructor
public class LightRAGController {

    private final LightRAGService ragService;
    private final DocumentService documentService;
    private final MessageService messageService;
    private final MinioStorageService minioStorageService;
    private final Semaphore docSemaphore;

    @PostMapping("/import")
    public R<String> importFiles(
            @RequestParam("files") MultipartFile[] files) {

        log.info("[kxj: API /import 收到{}个文件]", files.length);

        // 预读取文件内容到内存，避免请求结束后 Spring 清理 multipart 临时文件
        record FileTask(String originalName, String contentType, byte[] bytes, long size) {}
        List<FileTask> tasks = Arrays.stream(files).map(f -> {
            try {
                return new FileTask(f.getOriginalFilename(), f.getContentType(), f.getBytes(), f.getSize());
            } catch (IOException e) {
                throw new RuntimeException("读取文件失败: " + f.getOriginalFilename(), e);
            }
        }).toList();

        int fileCount = tasks.size();
        CompletableFuture.runAsync(() -> {
            try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                for (FileTask task : tasks) {
                    executor.submit(() -> {
                        try {
                            docSemaphore.acquire();
                            documentService.uploadAndIndex(task.originalName(), task.contentType(), task.bytes(), task.size());
                            log.info("[kxj: 文件导入成功(MinIO+PG+RAG) - {}]", task.originalName());
                        } catch (Exception e) {
                            log.error("[kxj: 文件导入失败 - {}]", task.originalName(), e);
                        } finally {
                            docSemaphore.release();
                        }
                    });
                }
            }
        });

        return R.ok("已提交导入任务，共" + fileCount + "个文件正在后台处理");
    }

    @PostMapping("/query")
    public R<String> query(@RequestBody QueryRequest request) {
        String mode = request.mode() != null ? request.mode() : "hybrid";
        log.info("[kxj: API /query mode={} 收到问题={}]", mode, request.query());

        Message msg = messageService.saveQuestion(request.query(), mode);

        String answer = ragService.query(request.query(), mode);
        messageService.saveAnswer(msg.getId(), answer);
        log.info("[kxj: API /query 回答:{}]",answer);
        return R.ok(answer);

    }

    @GetMapping("/messages")
    public R<List<Message>> messages() {
        return R.ok(messageService.listAll());
    }


    @GetMapping("/list")
    public R<List<Document>> list() {
        return R.ok(documentService.listAll());
    }

    @GetMapping("/doc/{id}")
    public ResponseEntity<byte[]> getDocument(@PathVariable String id) {
        log.info("[kxj: API /doc/get - {}]", id);
        Document doc = documentService.getById(id);
        byte[] bytes = minioStorageService.download(doc.getMinioPath());
        String contentType = doc.getContentType();
        if (contentType == null || contentType.isBlank()) {
            contentType = MediaType.APPLICATION_OCTET_STREAM_VALUE;
        }
        String encodedName = URLEncoder.encode(doc.getOriginalName(), StandardCharsets.UTF_8).replace("+", "%20");
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(contentType))
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename*=UTF-8''" + encodedName)
                .body(bytes);
    }

    @DeleteMapping("/{id}")
    public R<Void> delete(@PathVariable String id) {
        log.info("[kxj: API /doc/delete - {}]", id);
        documentService.delete(id);
        return R.ok();
    }


    public record QueryRequest(String query, String mode) {
    }

}