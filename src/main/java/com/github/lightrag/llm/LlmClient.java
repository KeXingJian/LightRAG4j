package com.github.lightrag.llm;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;


import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;


// TODO: LLM输出完全黑盒。complete()返回的文本格式、内容、长度均不可控，不同模型差异极大。
// TODO: embed()返回的向量维度/数值取决于embedding模型，更换模型后向量空间不兼容。
// TODO: max_tokens=8192限制输出长度，超长chunk可能导致输出被截断，Tuple行不完整。
// TODO: temperature=0.0不保证确定性输出，不同模型实现差异大。
/**
 * OpenAI兼容LLM客户端
 */
@Slf4j
@RequiredArgsConstructor
public class LlmClient {

    private final String baseUrl;
    private final String apiKey;
    private final String model;
    private final String embeddingModel;
    private final HttpClient httpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(30))
        .build();
    private final ObjectMapper mapper = new ObjectMapper();


    private static final int MAX_RETRIES = 3;
    private static final Duration REQUEST_TIMEOUT = Duration.ofMinutes(5);


    public String complete(String prompt) {
        long start = System.currentTimeMillis();
        for (int attempt = 1; attempt <= MAX_RETRIES; attempt++) {
            try {
                Map<String, Object> requestBody = new java.util.HashMap<>();
                requestBody.put("model", model);
                requestBody.put("messages", List.of(Map.of("role", "user", "content", prompt)));
                requestBody.put("temperature", 0.0);
                requestBody.put("max_tokens", 8192);

                String body = mapper.writeValueAsString(requestBody);
                HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/chat/completions"))
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .timeout(REQUEST_TIMEOUT)
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
                HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
                String respBody = response.body();
                log.debug("[kxj: LLM响应 HTTP={} body={}]", response.statusCode(), respBody.substring(0, Math.min(200, respBody.length())));

                JsonNode root = mapper.readTree(respBody);

                if (root.has("error")) {
                    String errMsg = root.path("error").path("message").asString("unknown error");
                    throw new RuntimeException("API错误: " + errMsg);
                }

                JsonNode choices = root.path("choices");
                if (choices.isMissingNode() || !choices.isArray() || choices.isEmpty()) {
                    throw new RuntimeException("API响应格式异常，无choices: " + respBody.substring(0, Math.min(500, respBody.length())));
                }

                JsonNode message = choices.get(0).path("message");
                if (message.isMissingNode()) {
                    JsonNode text = choices.get(0).path("text");
                    if (!text.isMissingNode()) return text.asString();
                    throw new RuntimeException("API响应格式异常，无message: " + respBody.substring(0, Math.min(500, respBody.length())));
                }

                String result = message.path("content").asString();
                log.info("[kxj: LLM complete耗时 - {}ms, prompt长度={}]", System.currentTimeMillis() - start, prompt.length());
                return result;
            } catch (RuntimeException e) {
                if (attempt < MAX_RETRIES) {
                    log.warn("[kxj: LLM调用失败 第{}次重试...] {}", attempt, e.getMessage());
                    try { Thread.sleep(3000L * attempt); } catch (InterruptedException ignored) {}
                } else {
                    log.error("[kxj: LLM调用失败, 总耗时{}ms]", System.currentTimeMillis() - start, e);
                    throw e;
                }
            } catch (Exception e) {
                if (attempt < MAX_RETRIES) {
                    log.warn("[kxj: LLM调用异常 第{}次重试...] {}", attempt, e.getMessage());
                    try { Thread.sleep(3000L * attempt); } catch (InterruptedException ignored) {}
                } else {
                    log.error("[kxj: LLM调用失败, 总耗时{}ms]", System.currentTimeMillis() - start, e);
                    throw new RuntimeException("LLM调用失败", e);
                }
            }
        }
        log.error("[kxj: LLM调用失败: 超过最大重试次数, 总耗时{}ms]", System.currentTimeMillis() - start);
        throw new RuntimeException("LLM调用失败: 超过最大重试次数");
    }

    // TODO: 向量值完全黑盒，取决于embedding模型。更换模型后维度可能不同，已有向量失效。
    // TODO: 同一文本在不同时间/不同模型下向量值不同，导致检索结果不一致。
    public List<Float> embed(String text) {
        long start = System.currentTimeMillis();
        for (int attempt = 1; attempt <= MAX_RETRIES; attempt++) {
            try {
                String body = mapper.writeValueAsString(Map.of(
                    "model", embeddingModel,
                    "input", text
                ));
                HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/embeddings"))
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .timeout(REQUEST_TIMEOUT)
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
                HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
                String respBody = response.body();
                log.debug("[kxj: Embedding响应 HTTP={} body={}]", response.statusCode(), respBody.substring(0, Math.min(200, respBody.length())));

                JsonNode root = mapper.readTree(respBody);

                if (root.has("error")) {
                    String errMsg = root.path("error").path("message").asString("unknown error");
                    throw new RuntimeException("Embedding API错误: " + errMsg);
                }

                JsonNode data = root.path("data");
                if (data.isMissingNode() || !data.isArray() || data.isEmpty()) {
                    throw new RuntimeException("Embedding响应格式异常: " + respBody.substring(0, Math.min(500, respBody.length())));
                }

                JsonNode embedding = data.get(0).path("embedding");
                List<Float> vec = new ArrayList<>();
                for (JsonNode n : embedding) {
                    vec.add(n.floatValue());
                }
                log.info("[kxj: LLM embed耗时 - {}ms, text长度={}]", System.currentTimeMillis() - start, text.length());
                return vec;
            } catch (RuntimeException e) {
                if (attempt < MAX_RETRIES) {
                    log.warn("[kxj: Embedding调用失败 第{}次重试...] {}", attempt, e.getMessage());
                    try { Thread.sleep(2000L * attempt); } catch (InterruptedException ignored) {}
                } else {
                    log.error("[kxj: Embedding调用失败, 总耗时{}ms]", System.currentTimeMillis() - start, e);
                    throw e;
                }
            } catch (Exception e) {
                if (attempt < MAX_RETRIES) {
                    log.warn("[kxj: Embedding调用异常 第{}次重试...] {}", attempt, e.getMessage());
                    try { Thread.sleep(2000L * attempt); } catch (InterruptedException ignored) {}
                } else {
                    log.error("[kxj: Embedding调用失败, 总耗时{}ms]", System.currentTimeMillis() - start, e);
                    throw new RuntimeException("Embedding调用失败", e);
                }
            }
        }
        log.error("[kxj: Embedding调用失败: 超过最大重试次数, 总耗时{}ms]", System.currentTimeMillis() - start);
        throw new RuntimeException("Embedding调用失败: 超过最大重试次数");
    }
}
