package com.github.lightrag.config;

import com.github.lightrag.llm.LlmClient;
import com.github.lightrag.storage.Neo4jGraphStorage;
import com.github.lightrag.storage.QdrantVectorStorage;
import com.github.lightrag.storage.VectorStorage;
import io.minio.MinioClient;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.neo4j.driver.AuthTokens;
import org.neo4j.driver.GraphDatabase;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.stereotype.Component;

import java.util.concurrent.Semaphore;

/**
 * LightRAG配置类: Neo4j + Qdrant + LLM
 */
@Slf4j
@Configuration
@RequiredArgsConstructor
public class AppConfig {

    private final LightRagProperties props;

    @Bean
    public Neo4jGraphStorage neo4jGraphStorage() {
        log.info("[kxj: Neo4j连接 - uri={}]", props.getNeo4j().getUri());
        var driver = GraphDatabase.driver(
                props.getNeo4j().getUri(),
                AuthTokens.basic(props.getNeo4j().getUsername(), props.getNeo4j().getPassword())
        );
        var storage = new Neo4jGraphStorage(driver);
        storage.initSchema();
        log.info("[kxj: Neo4j存储初始化完成]");
        return storage;
    }

    @Bean
    public VectorStorage vectorStorage() {
        log.info("[kxj: Qdrant连接 - host={}:{}, dim={}]", props.getQdrant().getHost(), props.getQdrant().getPort(), props.getQdrant().getDimension());
        return new QdrantVectorStorage(props.getQdrant().getHost(), props.getQdrant().getPort(), props.getQdrant().getDimension());
    }

    @Bean
    public LlmClient llmClient() {
        log.info("[kxj: LLM客户端初始化 - model={}]", props.getLlm().getModel());
        return new LlmClient(
                props.getLlm().getBaseUrl(),
                props.getLlm().getApiKey(),
                props.getLlm().getModel(),
                props.getLlm().getEmbeddingModel()
        );
    }

    @Bean
    public Semaphore docSemaphore() {
        int permits = props.getConcurrency().getDocParallelism();
        log.info("[kxj: 文档并发信号量 - permits={}]", permits);
        return new Semaphore(permits);
    }

    @Bean
    public MinioClient minioClient() {
        log.info("[kxj: MinIO连接 - endpoint={}, bucket={}]", minioProps.getEndpoint(), minioProps.getBucket());
        return MinioClient.builder()
                .endpoint(minioProps.getEndpoint())
                .credentials(minioProps.getAccessKey(), minioProps.getSecretKey())
                .build();
    }

    private final MinioProperties minioProps;

    @Component
    @ConfigurationProperties(prefix = "minio")
    @Data
    public static class MinioProperties {
        private String endpoint;
        private String accessKey;
        private String secretKey;
        private String bucket = "lightrag-docs";
    }

    @Component
    @ConfigurationProperties(prefix = "lightrag")
    @Data
    public static class LightRagProperties {
        private Neo4j neo4j = new Neo4j();
        private Qdrant qdrant = new Qdrant();
        private Llm llm = new Llm();
        private Concurrency concurrency = new Concurrency();
        private Semantic semantic = new Semantic();

        @Data
        public static class Neo4j {
            private String uri;
            private String username;
            private String password;
        }

        @Data
        public static class Semantic {
            private HybridSearch hybridSearch = new HybridSearch();
            private RrfFusion rrfFusion = new RrfFusion();
            private SemanticChunking semanticChunking = new SemanticChunking();
            private PreFiltering preFiltering = new PreFiltering();
            private PassageLevel passageLevel = new PassageLevel();

            @Data
            public static class HybridSearch {
                private double bm25Boost = 0.3;
                private double vectorBoost = 0.7;
            }

            @Data
            public static class RrfFusion {
                private int k = 60;
            }


            @Data
            public static class SemanticChunking {
                private double threshold = 0.72;
            }

            @Data
            public static class PreFiltering {
                private int candidateLimit = 500;
            }

            @Data
            public static class PassageLevel {
                private int maxPassagesPerChunk = 5;
                private int topK = 10;
            }
        }

        @Data
        public static class Qdrant {
            private String host;
            private int port;
            private int dimension = 1024;
        }

        @Data
        public static class Llm {
            private String baseUrl;
            private String apiKey;
            private String model;
            private String embeddingModel;
            private double overlapRatio;
            private int chunkSize;
            private int maxContextTokens = 28000;
            private Extract extract = new Extract();

            @Data
            public static class Extract {
                private int maxInputTokens = 24000;
            }
        }

        @Data
        public static class Concurrency {
            private int docParallelism = 3;
        }


    }
}
