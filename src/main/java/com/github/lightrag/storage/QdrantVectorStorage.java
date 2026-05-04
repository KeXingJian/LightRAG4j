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

/**
 * Qdrant向量存储实现 (REST API)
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

    public QdrantVectorStorage(String host, int port, int dim) {
        this.host = host;
        this.port = port;
        this.dim = dim;
        init();
    }

    private void init() {
        try {
            //生成两个向量集合
            createCollectionIfNotExists(ENTITY_COLLECTION);
            createCollectionIfNotExists(RELATION_COLLECTION);
            log.info("[kxj: Qdrant collection初始化完成, dim={}]", dim);
        } catch (Exception e) {
            log.error("[kxj: Qdrant初始化失败]", e);
            throw new RuntimeException("Qdrant初始化失败", e);
        }
    }

    private void createCollectionIfNotExists(String name) throws Exception {
        HttpRequest check = HttpRequest.newBuilder()
            .uri(URI.create(baseUrl() + "/collections/" + name))
            .GET()
            .build();
        HttpResponse<String> resp = httpClient.send(check, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() == 200) {
            return;
        }

        ObjectNode body = mapper.createObjectNode();
        ObjectNode vectors = mapper.createObjectNode();
        vectors.put("size", dim);
        vectors.put("distance", "Cosine");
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
    }

    @Override
    public void upsertEntity(String name, List<Float> vector) {
        upsertPoint(ENTITY_COLLECTION, name, vector,
            mapper.createObjectNode().put("name", name));
    }

    @Override
    public void upsertRelation(String source, String target, List<Float> vector) {
        String id = source + "|<>|" + target;
        ObjectNode payload = mapper.createObjectNode();
        payload.put("source", source);
        payload.put("target", target);
        upsertPoint(RELATION_COLLECTION, id, vector, payload);
    }

    private void upsertPoint(String collection, String id, List<Float> vector, ObjectNode payload) {
        try {
            ObjectNode point = mapper.createObjectNode();
            point.put("id", id);
            ArrayNode vec = mapper.createArrayNode();
            for (Float f : vector) vec.add(f);
            point.set("vector", vec);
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
        } catch (Exception e) {
            log.error("[kxj: Qdrant upsert失败]", e);
        }
    }

    @Override
    public List<String> searchEntities(List<Float> queryVector, int topK) {
        return search(ENTITY_COLLECTION, queryVector, topK, "name");
    }

    @Override
    public List<String[]> searchRelations(List<Float> queryVector, int topK) {
        List<String[]> results = new ArrayList<>();
        try {
            ObjectNode body = mapper.createObjectNode();
            ArrayNode vec = mapper.createArrayNode();
            for (Float f : queryVector) vec.add(f);
            body.set("vector", vec);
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

    private List<String> search(String collection, List<Float> queryVector, int topK, String payloadKey) {
        List<String> results = new ArrayList<>();
        try {
            ObjectNode body = mapper.createObjectNode();
            ArrayNode vec = mapper.createArrayNode();
            for (Float f : queryVector) vec.add(f);
            body.set("vector", vec);
            body.put("limit", topK);
            body.put("with_payload", true);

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
        } catch (Exception e) {
            log.error("[kxj: Qdrant检索失败]", e);
        }
        return results;
    }

    private String baseUrl() {
        return "http://" + host + ":" + port;
    }
}
