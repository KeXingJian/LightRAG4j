package com.github.lightrag.storage;


import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Qdrant向量存储实现 (REST API)
 * 支持 named vectors (多向量字段)
 */
@Slf4j
public class QdrantVectorStorage implements VectorStorage {

    private final String host;
    private final int port;
    private final int dim;
    private final HttpClient httpClient = HttpClient.newHttpClient();
    private final ObjectMapper mapper = new ObjectMapper();

    private static final String ENTITY_COLLECTION = "lightrag_entities";
    private static final String RELATION_COLLECTION = "lightrag_relations";
    private static final String PASSAGE_COLLECTION = "lightrag_passages";

    // Named vector 名称定义
    public static final String VECTOR_NAME = "name";
    public static final String VECTOR_DESCRIPTION = "description";
    public static final String VECTOR_KEYWORDS = "keywords";

    public QdrantVectorStorage(String host, int port, int dim) {
        this.host = host;
        this.port = port;
        this.dim = dim;
        init();
    }

    private void init() {
        try {
            // 创建支持 named vectors 的 collection
            createCollectionWithNamedVectors(ENTITY_COLLECTION, List.of(VECTOR_NAME, VECTOR_DESCRIPTION));
            createCollectionWithNamedVectors(RELATION_COLLECTION, List.of(VECTOR_KEYWORDS, VECTOR_DESCRIPTION));
            createCollectionWithNamedVectors(PASSAGE_COLLECTION, List.of(VECTOR_NAME));
            log.info("[kxj: Qdrant collection初始化完成, dim={}, 支持named vectors + passage]", dim);
        } catch (Exception e) {
            log.error("[kxj: Qdrant初始化失败]", e);
            throw new RuntimeException("Qdrant初始化失败", e);
        }
    }

    /**
     * 创建支持 named vectors 的 collection
     */
    private void createCollectionWithNamedVectors(String name, List<String> vectorNames) throws Exception {
        HttpRequest check = HttpRequest.newBuilder()
            .uri(URI.create(baseUrl() + "/collections/" + name))
            .GET()
            .build();
        HttpResponse<String> resp = httpClient.send(check, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() == 200) {
            // Collection 已存在，检查是否需要升级
            log.info("[kxj: Qdrant collection '{}' 已存在]", name);
            return;
        }

        ObjectNode body = mapper.createObjectNode();
        ObjectNode vectors = mapper.createObjectNode();

        // 为每个 vector name 创建配置
        for (String vName : vectorNames) {
            ObjectNode vConfig = mapper.createObjectNode();
            vConfig.put("size", dim);
            vConfig.put("distance", "Cosine");
            vectors.set(vName, vConfig);
        }

        body.set("vectors", vectors);

        HttpRequest create = HttpRequest.newBuilder()
            .uri(URI.create(baseUrl() + "/collections/" + name))
            .header("Content-Type", "application/json")
            .PUT(HttpRequest.BodyPublishers.ofString(body.toString()))
            .build();
        HttpResponse<String> createResp = httpClient.send(create, HttpResponse.BodyHandlers.ofString());
        if (createResp.statusCode() != 200) {
            throw new RuntimeException("创建collection失败: " + createResp.body());
        }
        log.info("[kxj: Qdrant collection '{}' 创建成功, vectors={}]", name, vectorNames);
    }

    @Override
    public void upsertEntity(String name, List<Float> vector) {
        // 向后兼容: 使用默认 vector name "name"
        upsertEntityVectors(name, Map.of(VECTOR_NAME, vector));
    }

    @Override
    public void upsertRelation(String source, String target, List<Float> vector) {
        // 向后兼容: 使用默认 vector name "keywords"
        upsertRelationVectors(source, target, Map.of(VECTOR_KEYWORDS, vector));
    }

    @Override
    public void upsertEntityVectors(String name, Map<String, List<Float>> vectors) {
        ObjectNode payload = mapper.createObjectNode();
        payload.put("name", name);
        upsertPointWithNamedVectors(ENTITY_COLLECTION, name, vectors, payload);
    }

    @Override
    public void upsertRelationVectors(String source, String target, Map<String, List<Float>> vectors) {
        String id = source + "|<>|" + target;
        ObjectNode payload = mapper.createObjectNode();
        payload.put("source", source);
        payload.put("target", target);
        upsertPointWithNamedVectors(RELATION_COLLECTION, id, vectors, payload);
    }

    private void upsertPointWithNamedVectors(String collection, String id, Map<String, List<Float>> vectors, ObjectNode payload) {
        long start = System.currentTimeMillis();
        try {
            ObjectNode point = mapper.createObjectNode();
            point.put("id", id);

            // 构建 named vectors
            ObjectNode vectorObj = mapper.createObjectNode();
            for (Map.Entry<String, List<Float>> entry : vectors.entrySet()) {
                ArrayNode vec = mapper.createArrayNode();
                for (Float f : entry.getValue()) vec.add(f);
                vectorObj.set(entry.getKey(), vec);
            }
            point.set("vector", vectorObj);
            point.set("payload", payload);

            ObjectNode body = mapper.createObjectNode();
            ArrayNode points = mapper.createArrayNode();
            points.add(point);
            body.set("points", points);

            HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl() + "/collections/" + collection + "/points?wait=true"))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build();
            httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            log.info("[kxj: Qdrant upsertPoint耗时{}ms, collection={}, id={}]", System.currentTimeMillis() - start, collection, id);
        } catch (Exception e) {
            log.error("[kxj: Qdrant upsert失败, 耗时{}ms]", System.currentTimeMillis() - start, e);
        }
    }

    @Override
    public List<String> searchEntities(List<Float> queryVector, int topK) {
        return searchWithNamedVector(ENTITY_COLLECTION, VECTOR_NAME, queryVector, topK, "name");
    }

    @Override
    public List<String> searchEntities(String vectorName, List<Float> queryVector, int topK) {
        return searchWithNamedVector(ENTITY_COLLECTION, vectorName, queryVector, topK, "name");
    }

    @Override
    public List<String[]> searchRelations(List<Float> queryVector, int topK) {
        return searchRelationsWithNamedVector(VECTOR_KEYWORDS, queryVector, topK);
    }

    @Override
    public List<String[]> searchRelations(String vectorName, List<Float> queryVector, int topK) {
        return searchRelationsWithNamedVector(vectorName, queryVector, topK);
    }

    private List<String[]> searchRelationsWithNamedVector(String vectorName, List<Float> queryVector, int topK) {
        List<String[]> results = new ArrayList<>();
        try {
            ObjectNode body = mapper.createObjectNode();

            // named vector search
            ObjectNode vectorObj = mapper.createObjectNode();
            ArrayNode vec = mapper.createArrayNode();
            for (Float f : queryVector) vec.add(f);
            vectorObj.set(vectorName, vec);
            body.set("vector", vectorObj);

            body.put("limit", topK);
            body.put("with_payload", true);

            HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl() + "/collections/" + RELATION_COLLECTION + "/points/search"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build();
            HttpResponse<String> resp = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            JsonNode root = mapper.readTree(resp.body());
            for (JsonNode result : root.path("result")) {
                JsonNode payload = result.path("payload");
                results.add(new String[]{
                        payload.path("source").asString(),
                        payload.path("target").asString()
                });
            }
        } catch (Exception e) {
            log.error("[kxj: Qdrant检索失败]", e);
        }
        return results;
    }

    private List<String> searchWithNamedVector(String collection, String vectorName, List<Float> queryVector, int topK, String payloadKey) {
        return searchWithNamedVector(collection, vectorName, queryVector, topK, payloadKey, null);
    }

    /**
     * 支持 payload filter 的 named vector 搜索
     * @param filterPayloadKey payload key 用于过滤 (如 "name")
     * @param filterValues 候选值集合 (为空时不应用 filter)
     */
    private List<String> searchWithNamedVector(String collection, String vectorName, List<Float> queryVector, int topK, String payloadKey, Set<String> filterValues) {
        long start = System.currentTimeMillis();
        List<String> results = new ArrayList<>();
        try {
            ObjectNode body = mapper.createObjectNode();

            // named vector search
            ObjectNode vectorObj = mapper.createObjectNode();
            ArrayNode vec = mapper.createArrayNode();
            for (Float f : queryVector) vec.add(f);
            vectorObj.set(vectorName, vec);
            body.set("vector", vectorObj);

            body.put("limit", topK);
            body.put("with_payload", true);

            // 应用 payload filter (Qdrant match.any)
            if (filterValues != null && !filterValues.isEmpty()) {
                ArrayNode mustArray = mapper.createArrayNode();
                ObjectNode matchCondition = mapper.createObjectNode();
                ObjectNode matchNode = mapper.createObjectNode();
                ArrayNode anyArray = mapper.createArrayNode();
                for (String v : filterValues) anyArray.add(v);
                matchNode.set("any", anyArray);
                matchCondition.set("key", mapper.valueToTree(payloadKey));
                matchCondition.set("match", matchNode);
                mustArray.add(matchCondition);
                ObjectNode filterObj = mapper.createObjectNode();
                filterObj.set("must", mustArray);
                body.set("filter", filterObj);
            }

            HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl() + "/collections/" + collection + "/points/search"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build();
            HttpResponse<String> resp = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            JsonNode root = mapper.readTree(resp.body());
            for (JsonNode result : root.path("result")) {
                results.add(result.path("payload").path(payloadKey).asString());
            }
            log.info("[kxj: Qdrant searchWithNamedVector耗时{}ms, collection={}, 返回{}个]", System.currentTimeMillis() - start, collection, results.size());
        } catch (Exception e) {
            log.error("[kxj: Qdrant检索失败, 耗时{}ms]", System.currentTimeMillis() - start, e);
        }
        return results;
    }

    @Override
    public List<String> searchEntities(List<Float> queryVector, int topK, Set<String> candidateNames) {
        if (candidateNames == null || candidateNames.isEmpty()) {
            return searchEntities(queryVector, topK);
        }
        log.info("[kxj: Qdrant实体检索 - 预过滤候选{}个]", candidateNames.size());
        return searchWithNamedVector(ENTITY_COLLECTION, VECTOR_NAME, queryVector, topK, "name", candidateNames);
    }

    @Override
    public List<String> searchEntities(String vectorName, List<Float> queryVector, int topK, Set<String> candidateNames) {
        if (candidateNames == null || candidateNames.isEmpty()) {
            return searchEntities(vectorName, queryVector, topK);
        }
        log.info("[kxj: Qdrant实体检索({}) - 预过滤候选{}个]", vectorName, candidateNames.size());
        return searchWithNamedVector(ENTITY_COLLECTION, vectorName, queryVector, topK, "name", candidateNames);
    }

    @Override
    public List<String[]> searchRelations(List<Float> queryVector, int topK, Set<String> candidatePairs) {
        if (candidatePairs == null || candidatePairs.isEmpty()) {
            return searchRelations(queryVector, topK);
        }
        log.info("[kxj: Qdrant关系检索 - 预过滤候选{}个]", candidatePairs.size());
        return searchRelationsWithNamedVector(VECTOR_KEYWORDS, queryVector, topK, candidatePairs);
    }

    @Override
    public List<String[]> searchRelations(String vectorName, List<Float> queryVector, int topK, Set<String> candidatePairs) {
        if (candidatePairs == null || candidatePairs.isEmpty()) {
            return searchRelations(vectorName, queryVector, topK);
        }
        log.info("[kxj: Qdrant关系检索({}) - 预过滤候选{}个]", vectorName, candidatePairs.size());
        return searchRelationsWithNamedVector(vectorName, queryVector, topK, candidatePairs);
    }

    private List<String[]> searchRelationsWithNamedVector(String vectorName, List<Float> queryVector, int topK, Set<String> candidatePairs) {
        long start = System.currentTimeMillis();
        List<String[]> results = new ArrayList<>();
        try {
            ObjectNode body = mapper.createObjectNode();

            ObjectNode vectorObj = mapper.createObjectNode();
            ArrayNode vec = mapper.createArrayNode();
            for (Float f : queryVector) vec.add(f);
            vectorObj.set(vectorName, vec);
            body.set("vector", vectorObj);

            body.put("limit", topK);
            body.put("with_payload", true);

            // 应用 payload filter: source|<>|target 在候选集中
            if (candidatePairs != null && !candidatePairs.isEmpty()) {
                ArrayNode shouldArray = mapper.createArrayNode();
                for (String pair : candidatePairs) {
                    String[] parts = pair.split("\\|<>\\|", 2);
                    if (parts.length != 2) continue;
                    ObjectNode mustGroup = mapper.createObjectNode();
                    ArrayNode mustArray = mapper.createArrayNode();

                    ObjectNode sourceMatch = mapper.createObjectNode();
                    ObjectNode sMatch = mapper.createObjectNode();
                    sMatch.put("value", parts[0]);
                    sourceMatch.set("key", mapper.valueToTree("source"));
                    sourceMatch.set("match", sMatch);
                    mustArray.add(sourceMatch);

                    ObjectNode targetMatch = mapper.createObjectNode();
                    ObjectNode tMatch = mapper.createObjectNode();
                    tMatch.put("value", parts[1]);
                    targetMatch.set("key", mapper.valueToTree("target"));
                    targetMatch.set("match", tMatch);
                    mustArray.add(targetMatch);

                    mustGroup.set("must", mustArray);
                    shouldArray.add(mustGroup);
                }
                ObjectNode filterObj = mapper.createObjectNode();
                filterObj.set("should", shouldArray);
                body.set("filter", filterObj);
            }

            HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl() + "/collections/" + RELATION_COLLECTION + "/points/search"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build();
            HttpResponse<String> resp = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            JsonNode root = mapper.readTree(resp.body());
            for (JsonNode result : root.path("result")) {
                JsonNode payload = result.path("payload");
                results.add(new String[]{
                        payload.path("source").asString(),
                        payload.path("target").asString()
                });
            }
            log.info("[kxj: Qdrant searchRelationsWithNamedVector耗时{}ms, 返回{}个]", System.currentTimeMillis() - start, results.size());
        } catch (Exception e) {
            log.error("[kxj: Qdrant检索失败, 耗时{}ms]", System.currentTimeMillis() - start, e);
        }
        return results;
    }

    // ---- 段落级检索实现 ----

    @Override
    public void upsertPassage(String chunkId, int passageIndex, String text, List<Float> vector) {
        long start = System.currentTimeMillis();
        try {
            String id = chunkId + "_passage_" + passageIndex;
            ObjectNode payload = mapper.createObjectNode();
            payload.put("chunk_id", chunkId);
            payload.put("passage_index", passageIndex);
            payload.put("text", text);
            payload.put("doc_type", "passage");

            ObjectNode point = mapper.createObjectNode();
            point.put("id", id);

            ObjectNode vectorObj = mapper.createObjectNode();
            ArrayNode vec = mapper.createArrayNode();
            for (Float f : vector) vec.add(f);
            vectorObj.set(VECTOR_NAME, vec);
            point.set("vector", vectorObj);
            point.set("payload", payload);

            ObjectNode body = mapper.createObjectNode();
            ArrayNode points = mapper.createArrayNode();
            points.add(point);
            body.set("points", points);

            HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl() + "/collections/" + PASSAGE_COLLECTION + "/points?wait=true"))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build();
            httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            log.info("[kxj: Qdrant upsertPassage耗时{}ms, chunkId={}, passageIndex={}]", System.currentTimeMillis() - start, chunkId, passageIndex);
        } catch (Exception e) {
            log.error("[kxj: Qdrant passage upsert失败, 耗时{}ms]", System.currentTimeMillis() - start, e);
        }
    }

    @Override
    public List<com.github.lightrag.model.PassageResult> searchPassages(List<Float> queryVector, int topK) {
        long start = System.currentTimeMillis();
        List<com.github.lightrag.model.PassageResult> results = new ArrayList<>();
        try {
            ObjectNode body = mapper.createObjectNode();

            ObjectNode vectorObj = mapper.createObjectNode();
            ArrayNode vec = mapper.createArrayNode();
            for (Float f : queryVector) vec.add(f);
            vectorObj.set(VECTOR_NAME, vec);
            body.set("vector", vectorObj);

            body.put("limit", topK);
            body.put("with_payload", true);

            HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl() + "/collections/" + PASSAGE_COLLECTION + "/points/search"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build();
            HttpResponse<String> resp = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            JsonNode root = mapper.readTree(resp.body());
            for (JsonNode result : root.path("result")) {
                JsonNode payload = result.path("payload");
                results.add(com.github.lightrag.model.PassageResult.builder()
                    .chunkId(payload.path("chunk_id").asString())
                    .passageIndex(payload.path("passage_index").asInt())
                    .text(payload.path("text").asString())
                    .score(result.path("score").asDouble())
                    .build());
            }
            log.info("[kxj: Qdrant searchPassages耗时{}ms, 返回{}个]", System.currentTimeMillis() - start, results.size());
        } catch (Exception e) {
            log.error("[kxj: Qdrant passage检索失败, 耗时{}ms]", System.currentTimeMillis() - start, e);
        }
        return results;
    }

    private String baseUrl() {
        return "http://" + host + ":" + port;
    }
}
