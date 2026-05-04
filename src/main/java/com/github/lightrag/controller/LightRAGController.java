package com.github.lightrag.controller;

import com.github.lightrag.model.dto.ImportResult;
import com.github.lightrag.model.R;
import com.github.lightrag.model.RetrieveResult;
import com.github.lightrag.service.FileParser;
import com.github.lightrag.service.LightRAGService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;

@Slf4j
@RestController
@RequestMapping("/api/v1/rag")
@RequiredArgsConstructor
public class LightRAGController {

    private final LightRAGService ragService;
    private final FileParser fileParser;
    private final Semaphore docSemaphore;

    @PostMapping("/import")
    public R<String> importFiles(
            @RequestParam("files") MultipartFile[] files) {

        log.info("[kxj: API /import 收到{}个文件", files.length);

        int fileCount = files.length;
        CompletableFuture.runAsync(() -> {
            try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                for (MultipartFile file : files) {
                    executor.submit(() -> {
                        String fileName = file.getOriginalFilename();
                        try {
                            docSemaphore.acquire();
                            String content = fileParser.parse(file);
                            ragService.insert(content);
                            log.info("[kxj: 文件导入成功 - {}]", fileName);
                        } catch (Exception e) {
                            log.error("[kxj: 文件导入失败 - {}]", fileName, e);
                        }finally {
                            docSemaphore.release();
                        }
                    });
                }
            }
        });

        return R.ok("已提交导入任务，共" + fileCount + "个文件正在后台处理");
    }

    @PostMapping("/query")
    public ResponseEntity<R<String>> query(@RequestBody QueryRequest request) {
        String mode = request.mode() != null ? request.mode() : "hybrid";
        log.info("[kxj: API /query mode={} 收到问题={}]", mode, request.query());
        String answer = ragService.query(request.query(), mode);
        log.info("[kxj: API /query 回答完成]");
        return ResponseEntity.ok(R.ok(answer));
    }



    public record QueryRequest(String query, String mode) {}

}