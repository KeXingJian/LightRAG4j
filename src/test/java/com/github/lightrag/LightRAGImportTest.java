package com.github.lightrag;

import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Slf4j
@SpringBootTest
public class LightRAGImportTest {

    @Autowired
    private WebApplicationContext context;

    private MockMvc mockMvc;

    private static final String DOCS_DIR = "docs";

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @Test
    void importSingleChapter() throws Exception {
        Path file = Paths.get(DOCS_DIR, "ch2.md");
        if (!Files.exists(file)) {
            log.warn("[kxj: 文件不存在: {}]", file.toAbsolutePath());
            return;
        }

        log.info("[kxj: 单章导入 - 文件={}]", file.getFileName());
        byte[] content = Files.readAllBytes(file);
        MockMultipartFile mockFile = new MockMultipartFile(
                "files", file.getFileName().toString(), "text/markdown", content);

        mockMvc.perform(multipart("/api/v1/rag/import")
                        .file(mockFile)
                        .param("chunkSize", "1200")
                        .param("overlapRatio", "0.2"))
                .andExpect(status().isOk())
                .andDo(result -> log.info("[kxj: 单章导入响应 - status={}, body={}]",
                        result.getResponse().getStatus(), result.getResponse().getContentAsString()));
        for (;;){
            Thread.sleep(10*1000);
            System.out.println("死循环等待");
        }
    }

    @Test
    void importAllDocs() throws Exception {
        Path docsPath = Paths.get(DOCS_DIR);
        if (!Files.exists(docsPath)) {
            log.warn("[kxj: docs目录不存在: {}]", docsPath.toAbsolutePath());
            return;
        }

        List<Path> chapterFiles;
        try (Stream<Path> paths = Files.list(docsPath)) {
            chapterFiles = paths
                    .filter(p -> {
                        String name = p.getFileName().toString();
                        return (name.endsWith(".md") || name.endsWith(".txt"))
                                && !name.equals("README.md") && !name.equals("index.md");
                    })
                    .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                    .toList();
        }

        log.info("[kxj: 批量导入 - 发现{}个文件]", chapterFiles.size());

        var requestBuilder = multipart("/api/v1/rag/import");
        for (Path file : chapterFiles) {
            byte[] content = Files.readAllBytes(file);
            requestBuilder.file(new MockMultipartFile(
                    "files", file.getFileName().toString(), "text/markdown", content));
            log.info("[kxj: 添加文件={}]", file.getFileName());
        }
        requestBuilder.param("chunkSize", "1200").param("overlapRatio", "0.2");

        mockMvc.perform(requestBuilder)
                .andExpect(status().isOk())
                .andDo(result -> log.info("[kxj: 批量导入响应 - status={}, body={}]",
                        result.getResponse().getStatus(), result.getResponse().getContentAsString()));

        for (;;){
            Thread.sleep(10*1000);
            System.out.println("死循环等待");

        }
    }


}