package com.github.lightrag.service;


import com.github.lightrag.config.AppConfig;
import com.github.lightrag.core.AnswerGenerator;
import com.github.lightrag.core.DualLevelRetriever;
import com.github.lightrag.core.GraphIndexer;
import com.github.lightrag.core.SemanticChunker;
import com.github.lightrag.model.Chunk;
import com.github.lightrag.model.RetrieveResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class LightRAGService {

    private final GraphIndexer graphIndexer;
    private final DualLevelRetriever dualLevelRetriever;
    private final AnswerGenerator answerGenerator;
    private final SemanticChunker semanticChunker;
    private final AppConfig.LightRagProperties props;

    public void insert(String document) {
        List<Chunk> chunks = chunkDocument(document);
        log.info("[kxj: 文档分块完成 - 共 {} 块]", chunks.size());
        graphIndexer.index(chunks);
    }


    public String query(String query, String mode) {
        log.info("[kxj: 查询 mode={} query={}]", mode, query);
        RetrieveResult result = dualLevelRetriever.retrieve(query, mode);

        return answerGenerator.generate(query, result);
    }


    List<Chunk> chunkDocument(String document) {
        if (document == null || document.isBlank()) {
            return List.of();
        }

        int chunkSize = props.getLlm().getChunkSize();
        double overlapRatio = props.getLlm().getOverlapRatio();

        return semanticChunker.chunk(document, chunkSize, overlapRatio);

//        if (props.getSemantic().getSemanticChunking().isEnabled()) {
//            log.info("[kxj: 使用语义感知分块]");
//            return semanticChunker.chunk(document, chunkSize, overlapRatio);
//        }
//        //TODO 语义感知分块将为一定,下述代码将去除
//        String[] sentences = document.split("(?<=。)|(?<=\\.\\s)|(?<=！)|(?<=？)|(?<=\\r?\\n\\r?\\n)");
//        List<Chunk> chunks = new ArrayList<>();
//        StringBuilder current = new StringBuilder();
//        int overlapSize = (int) (chunkSize * overlapRatio);
//
//        for (String sentence : sentences) {
//            if (current.length() + sentence.length() > chunkSize && !current.isEmpty()) {
//                chunks.add(buildChunk(current.toString().trim()));
//                if (overlapSize > 0 && current.length() > overlapSize) {
//                    String overlapText = current.substring(current.length() - overlapSize);
//                    current = new StringBuilder(overlapText);
//                } else {
//                    current = new StringBuilder();
//                }
//            }
//            current.append(sentence);
//        }
//
//        if (!current.isEmpty()) {
//            String lastChunk = current.toString().trim();
//            if (chunks.isEmpty() || !lastChunk.equals(chunks.getLast().getContent())) {
//                chunks.add(buildChunk(lastChunk));
//            }
//        }
//
//        log.info("[kxj: 分块详情 - 总块数:{}, overlapSize:{}字符]", chunks.size(), overlapSize);
//        return chunks;
    }


}