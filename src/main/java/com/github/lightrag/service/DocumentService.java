package com.github.lightrag.service;

import com.github.lightrag.model.Document;
import com.github.lightrag.repository.DocumentRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class DocumentService {

    private final DocumentRepository documentRepository;
    private final MinioStorageService minioStorageService;
    private final LightRAGService ragService;
    private final FileParser fileParser;

    @Transactional
    public void uploadAndIndex(String originalName, String contentType, byte[] fileBytes, long fileSize) {
        String objectName = UUID.randomUUID() + "_" + originalName;

        log.info("[kxj: 文档上传 - {} ({} bytes)]", originalName, fileSize);

        Document doc = Document.builder()
                .fileName(objectName)
                .originalName(originalName)
                .contentType(contentType)
                .fileSize(fileSize)
                .minioPath(objectName)
                .status(Document.DocStatus.UPLOADED)
                .build();
        doc = documentRepository.save(doc);

        boolean uploaded = false;
        try {
            //上传minio
            minioStorageService.upload(objectName,
                    new ByteArrayInputStream(fileBytes), fileBytes.length, contentType);
            uploaded = true;

            doc.setStatus(Document.DocStatus.PROCESSING);
            documentRepository.save(doc);

            //构建索引
            String content = fileParser.parse(fileBytes, originalName);
            ragService.insert(content);

            //更新状态
            doc.setStatus(Document.DocStatus.INDEXED);
            doc.setProcessedAt(LocalDateTime.now());
            documentRepository.save(doc);
            log.info("[kxj: 文档索引完成 - {}]", originalName);
        } catch (IOException e) {
            doc.setStatus(Document.DocStatus.FAILED);
            doc.setErrorMessage("解析文件失败: " + e.getMessage());
            documentRepository.save(doc);
            throw new RuntimeException("解析文件失败", e);
        } catch (RuntimeException e) {
            doc.setStatus(Document.DocStatus.FAILED);
            if (uploaded) {
                log.error("[kxj: 文档索引失败 - {}]", originalName, e);
                doc.setErrorMessage("索引失败: " + e.getMessage());
                documentRepository.save(doc);
            } else {
                doc.setErrorMessage("MinIO上传失败: " + e.getMessage());
                documentRepository.save(doc);
                throw new RuntimeException("文件上传MinIO失败", e);
            }
        }
    }

    public List<Document> listAll() {
        return documentRepository.findAllByOrderByCreatedAtDesc();
    }

    public Document getById(String id) {
        return documentRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("文档不存在: " + id));
    }

    @Transactional
    public void delete(String id) {
        Document doc = documentRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("文档不存在: " + id));
        minioStorageService.delete(doc.getMinioPath());
        documentRepository.delete(doc);
        log.info("[kxj: 文档删除完成 - {}]", doc.getOriginalName());
    }
}
