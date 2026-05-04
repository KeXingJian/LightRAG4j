package com.github.lightrag;


import com.github.lightrag.llm.LlmClient;
import com.github.lightrag.prompt.Prompts;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.*;

/**
 * 硅基流动多模型JSON输出质量测试
 * 测试目标：评估不同模型在实体关系提取和关键词提取任务中的JSON输出质量
 * 测试维度：
 * 1. JSON合法性（能否被Jackson解析）
 * 2. 字段完整性（entities/relations是否包含所有必要字段）
 * 3. 内容质量（实体名/描述是否合理，关键词是否与查询同语言）
 * 4. 关键词语言一致性（中文查询是否返回中文关键词）
 */
@Slf4j
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
public class ModelJsonOutputTest {

    private static final String BASE_URL = "https://api.siliconflow.cn/v1";
    private static final String API_KEY = "sk-cyqugqukxovbhdefsayegwjzohbtshcclshrodqcnkjfliux";

    private static final ObjectMapper mapper = new ObjectMapper();

    private static final String TEST_TEXT_CN =
            "布鲁克斯定律指出：向进度落后的项目中增加人手，只会使进度更加落后。" +
            "外科手术队伍包括外科医生、副手、管理员、编辑等角色。" +
            "软件项目中最关键的方面是保持概念完整性，这需要由一个人或极少数人的思维来统一设计。";


    private static final String TEST_QUERY_CN = "外科手术队伍的组织结构是怎样的？";

    private static final String ENTITY_TYPES = "Person, Organization, Location, Event, Concept, Method, Content, Artifact";


    private static final List<TestResult> results = Collections.synchronizedList(new ArrayList<>());

    @AfterAll
    static void printSummary() {
        log.info("\n{}", "=".repeat(120));
        for (String s : Arrays.asList("[kxj: 模型JSON输出质量测试总结报告]", "=".repeat(120), String.format("%-35s %-8s %-8s %-10s %-10s %-10s %-10s %-12s %-8s",
                "模型", "图构建", "关键提取", "JSON合法", "实体数", "关系数", "字段完整", "语言一致", "评分"), "-".repeat(120))) {
            log.info(s);
        }
        for (TestResult r : results) {
            String shortModel = r.model.replace("Qwen/", "").replace("deepseek-ai/", "DS/").replace("Pro/zai-org/", "");
            log.info(String.format("%-35s %-8s %-8s %-10s %-10d %-10d %-10s %-12s %-8d",
                    shortModel,
                    r.graphOk ? "OK" : "FAIL",
                    r.keywordOk ? "OK" : "FAIL",
                    r.jsonValid ? "YES" : "NO",
                    r.entityCount,
                    r.relationCount,
                    r.fieldComplete ? "YES" : "NO",
                    r.langConsistent ? "YES" : "NO",
                    r.score));
        }
        log.info("=".repeat(120));

        results.stream().max(Comparator.comparingInt(r -> r.score)).ifPresent(best -> log.info("[kxj: 推荐模型 = {} (评分: {})]", best.model, best.score));
    }

    private void testModel(String model) {
        LlmClient llm = new LlmClient(BASE_URL, API_KEY, model);
        TestResult result = new TestResult();
        result.model = model;

        log.info("\n" + "=".repeat(80));
        log.info("[kxj: 开始测试模型 = {}]", model);
        log.info("=".repeat(80));

        // ============ 测试1：图构建Prompt（中文） ============
        log.info("[kxj: --- 测试1: 图构建Prompt (中文) ---]");
        try {
            String prompt = Prompts.graphConstruct(TEST_TEXT_CN, ENTITY_TYPES, "Chinese");
            log.info("[kxj: Prompt长度={}]", prompt.length());
            long start = System.currentTimeMillis();
            String output = llm.complete(prompt);
            long elapsed = System.currentTimeMillis() - start;
            log.info("[kxj: LLM输出耗时={}ms, 长度={}]", elapsed, output.length());
            log.info("[kxj: LLM原始输出(前800字符)=\n{}]", output.substring(0, Math.min(800, output.length())));

            result.graphOk = true;
            result.graphRawOutput = output;
            result.graphLatencyMs = elapsed;

            // JSON合法性验证
            String jsonStr = extractJson(output);
            if (jsonStr != null) {
                JsonNode root = mapper.readTree(jsonStr);
                result.jsonValid = true;
                log.info("[kxj: JSON解析成功]");

                // 实体提取
                JsonNode entities = root.path("entities");
                if (entities.isArray()) {
                    result.entityCount = entities.size();
                    for (JsonNode e : entities) {
                        boolean hasAll = !e.path("name").asString("").isEmpty()
                                && !e.path("type").asString("").isEmpty()
                                && !e.path("description").asString("").isEmpty();
                        if (!hasAll) result.fieldComplete = false;
                    }
                    log.info("[kxj: 实体数量={}, 字段完整={}]", result.entityCount, result.fieldComplete);
                    // 打印前3个实体
                    for (int i = 0; i < Math.min(3, entities.size()); i++) {
                        JsonNode e = entities.get(i);
                        log.info("[kxj:   实体{}: name='{}', type='{}', desc='{}']",
                                i + 1, e.path("name").asString(), e.path("type").asString(),
                                truncate(e.path("description").asString()));
                    }
                } else {
                    result.fieldComplete = false;
                    log.warn("[kxj: entities不是数组]");
                }

                // 关系提取
                JsonNode relations = root.path("relations");
                if (relations.isArray()) {
                    result.relationCount = relations.size();
                    boolean relationsFieldComplete = true;
                    for (JsonNode r : relations) {
                        boolean hasAll = !r.path("source").asString("").isEmpty()
                                && !r.path("target").asString("").isEmpty()
                                && !r.path("description").asString("").isEmpty();
                        if (!hasAll) relationsFieldComplete = false;
                    }
                    result.fieldComplete = result.fieldComplete && relationsFieldComplete;
                    log.info("[kxj: 关系数量={}, 关系字段完整={}]", result.relationCount, relationsFieldComplete);
                    for (int i = 0; i < Math.min(3, relations.size()); i++) {
                        JsonNode r = relations.get(i);
                        log.info("[kxj:   关系{}: source='{}', target='{}', keywords='{}']",
                                i + 1, r.path("source").asString(), r.path("target").asString(),
                                r.path("keywords").asString());
                    }
                }

                // 检查是否有原文本中不存在的内容（幻觉检测）
                String allText = entities + relations.toString();
                boolean hasHallucination = allText.contains("股票") || allText.contains("Nexon")
                        || allText.contains("田径") || allText.contains("Noah Carter");
                if (hasHallucination) {
                    log.warn("[kxj: 检测到幻觉内容 - 模型输出了示例中的内容而非任务文本]");
                }
            } else {
                result.jsonValid = false;
                log.error("[kxj: JSON解析失败! 无法从输出中提取有效JSON]");
                log.error("[kxj: 原始输出=\n{}]", output);
            }
        } catch (Exception e) {
            result.graphOk = false;
            log.error("[kxj: 图构建测试异常: {}]", e.getMessage());
        }

        // ============ 测试2：关键词提取Prompt（中文） ============
        log.info("[kxj: --- 测试2: 关键词提取Prompt (中文) ---]");
        try {
            String prompt = Prompts.keywordsExtract(TEST_QUERY_CN, "Chinese");
            long start = System.currentTimeMillis();
            String output = llm.complete(prompt);
            long elapsed = System.currentTimeMillis() - start;
            log.info("[kxj: 关键词提取耗时={}ms, 输出长度={}]", elapsed, output.length());
            log.info("[kxj: 关键词原始输出=\n{}]", output.substring(0, Math.min(500, output.length())));

            result.keywordOk = true;
            result.keywordLatencyMs = elapsed;
            result.keywordRawOutput = output;

            String jsonStr = extractJson(output);
            if (jsonStr != null) {
                JsonNode root = mapper.readTree(jsonStr);
                JsonNode highKw = root.path("high_level_keywords");
                JsonNode lowKw = root.path("low_level_keywords");

                List<String> highList = new ArrayList<>();
                List<String> lowList = new ArrayList<>();
                if (highKw.isArray()) {
                    for (JsonNode n : highKw) highList.add(n.asString());
                }
                if (lowKw.isArray()) {
                    for (JsonNode n : lowKw) lowList.add(n.asString());
                }

                log.info("[kxj: 高级关键词({}) = {}]", highList.size(), highList);
                log.info("[kxj: 低级关键词({}) = {}]", lowList.size(), lowList);

                // 语言一致性检查：中文查询应该返回中文关键词
                boolean allChinese = true;
                for (String kw : highList) {
                    if (kw.matches("^[A-Za-z\\s]+$") && !kw.matches(".*[\\u4e00-\\u9fa5].*")) {
                        allChinese = false;
                        log.warn("[kxj: 高级关键词含英文: '{}']", kw);
                    }
                }
                for (String kw : lowList) {
                    if (kw.matches("^[A-Za-z\\s]+$") && !kw.matches(".*[\\u4e00-\\u9fa5].*")) {
                        allChinese = false;
                        log.warn("[kxj: 低级关键词含英文: '{}']", kw);
                    }
                }
                result.langConsistent = allChinese;
                log.info("[kxj: 语言一致性 = {}]", allChinese ? "通过" : "失败(含纯英文关键词)");

                // 检查是否包含查询中的核心词
                boolean hasCoreWords = false;
                String allKw = String.join(",", highList) + "," + String.join(",", lowList);
                if (allKw.contains("手术") || allKw.contains("外科") || allKw.contains("队伍") || allKw.contains("组织")) {
                    hasCoreWords = true;
                }
                log.info("[kxj: 是否包含查询核心词 = {}]", hasCoreWords);

            } else {
                log.error("[kxj: 关键词JSON解析失败]");
            }
        } catch (Exception e) {
            result.keywordOk = false;
            log.error("[kxj: 关键词提取测试异常: {}]", e.getMessage());
        }

        // ============ 评分 ============
        int score = 0;
        if (result.jsonValid) score += 30;
        if (result.graphOk) score += 10;
        if (result.keywordOk) score += 10;
        if (result.fieldComplete) score += 20;
        if (result.langConsistent) score += 15;
        if (result.entityCount >= 3 && result.entityCount <= 20) score += 10;
        if (result.relationCount >= 2 && result.relationCount <= 15) score += 5;
        result.score = score;
        log.info("[kxj: 模型={} 综合评分={}/100]", model, score);

        results.add(result);
    }

    private String extractJson(String output) {
        if (output == null || output.isBlank()) return null;
        String cleaned = output.trim();
        // 去除markdown代码块
        if (cleaned.startsWith("```json")) {
            cleaned = cleaned.substring(7);
        } else if (cleaned.startsWith("```")) {
            cleaned = cleaned.substring(3);
        }
        if (cleaned.endsWith("```")) {
            cleaned = cleaned.substring(0, cleaned.length() - 3);
        }
        cleaned = cleaned.trim();
        int start = cleaned.indexOf('{');
        int end = cleaned.lastIndexOf('}');
        if (start >= 0 && end > start) {
            return cleaned.substring(start, end + 1);
        }
        return null;
    }

    private String truncate(String s) {
        if (s == null) return "null";
        return s.length() <= 50 ? s : s.substring(0, 50) + "...";
    }

    static class TestResult {
        String model;
        boolean graphOk;
        boolean keywordOk;
        boolean jsonValid;
        boolean fieldComplete = true;
        boolean langConsistent = true;
        int entityCount;
        int relationCount;
        int score;
        long graphLatencyMs;
        long keywordLatencyMs;
        String graphRawOutput;
        String keywordRawOutput;
    }

    // ============ 逐模型测试 ============

    @Test
    @Order(1)
    void test_Qwen2_5_7B() {
        testModel("Qwen/Qwen2.5-7B-Instruct");
    }

    @Test
    @Order(2)
    void test_Qwen2_5_14B() {
        testModel("Qwen/Qwen2.5-14B-Instruct");
    }

    @Test
    @Order(3)
    void test_Qwen3_8B() {
        testModel("Qwen/Qwen3-8B");
    }

    @Test
    @Order(4)
    void test_Qwen3_14B() {
        testModel("Qwen/Qwen3-14B");
    }

    @Test
    @Order(5)
    void test_Qwen3_30B_A3B() {
        testModel("Qwen/Qwen3-30B-A3B");
    }

    @Test
    @Order(6)
    void test_GLM4_7() {
        testModel("Pro/zai-org/GLM-4.7");
    }

    @Test
    @Order(7)
    void test_DeepSeek_V3_2() {
        testModel("deepseek-ai/DeepSeek-V3.2");
    }

    @Test
    @Order(8)
    void test_Qwen3_5_9B() {
        testModel("Qwen/Qwen3.5-9B");
    }
}