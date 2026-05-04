package com.github.lightrag.core;

import com.github.lightrag.config.AppConfig;
import com.github.lightrag.llm.LlmClient;
import com.github.lightrag.model.CacheEntry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class LlmCacheServiceTest {

    @Mock
    private LlmClient llmClient;

    private AppConfig.LightRagProperties props;
    private LlmCacheService cacheService;

    @BeforeEach
    void setUp() {
        props = new AppConfig.LightRagProperties();
        props.getCache().setEnabled(true);
        props.getCache().setEnableForExtract(true);
        cacheService = new LlmCacheService(llmClient, props);
    }

    @Test
    @DisplayName("缓存命中 - 相同prompt+mode+cacheType返回缓存内容，不调用LLM")
    void shouldReturnCachedContentOnHit() {
        String prompt = "请提取以下文本的实体和关系：红楼梦第一回";
        String cachedContent = "{\"entities\":[],\"relations\":[]}";

        when(llmClient.complete(eq(prompt))).thenReturn(cachedContent);

        String result1 = cacheService.completeWithCache(prompt, "default", "extract", "chunk-001");
        assertEquals(cachedContent, result1);
        verify(llmClient, times(1)).complete(eq(prompt));

        String result2 = cacheService.completeWithCache(prompt, "default", "extract", "chunk-001");
        assertEquals(cachedContent, result2);
        verify(llmClient, times(1)).complete(eq(prompt)); // 仍1次，命中缓存
    }

    @Test
    @DisplayName("缓存未命中 - 不同prompt产生不同key，分别调LLM")
    void shouldCallLlmForEachUniquePrompt() {
        String prompt1 = "请提取实体：段落A";
        String prompt2 = "请提取实体：段落B";
        String content1 = "{\"entities\":[{\"name\":\"A\"}]}";
        String content2 = "{\"entities\":[{\"name\":\"B\"}]}";

        when(llmClient.complete(eq(prompt1))).thenReturn(content1);
        when(llmClient.complete(eq(prompt2))).thenReturn(content2);

        String result1 = cacheService.completeWithCache(prompt1, "default", "extract", "chunk-001");
        String result2 = cacheService.completeWithCache(prompt2, "default", "extract", "chunk-002");

        assertEquals(content1, result1);
        assertEquals(content2, result2);
        verify(llmClient).complete(eq(prompt1));
        verify(llmClient).complete(eq(prompt2));
    }

    @Test
    @DisplayName("不同mode产生不同缓存key - 同prompt但mode不同视为不同缓存")
    void shouldUseDifferentKeyForDifferentModes() {
        String prompt = "提取关键词：人工智能";
        String content = "[\"AI\",\"机器学习\"]";

        when(llmClient.complete(eq(prompt))).thenReturn(content);

        cacheService.completeWithCache(prompt, "default", "keywords", null);
        cacheService.completeWithCache(prompt, "local", "keywords", null);

        verify(llmClient, times(2)).complete(eq(prompt));
        assertEquals(2, cacheService.store().size());
    }

    @Test
    @DisplayName("cache.enabled=false 时绕过缓存直接调LLM")
    void shouldBypassCacheWhenGloballyDisabled() {
        props.getCache().setEnabled(false);

        String prompt = "提取关键词：测试";
        String content = "[\"test\"]";

        when(llmClient.complete(eq(prompt))).thenReturn(content);

        String result = cacheService.completeWithCache(prompt, "local", "keywords", null);

        assertEquals(content, result);
        verify(llmClient).complete(eq(prompt));
        assertTrue(cacheService.store().isEmpty());
    }

    @Test
    @DisplayName("enableForExtract=false 时 default 模式绕过缓存")
    void shouldBypassCacheWhenExtractCacheDisabled() {
        props.getCache().setEnableForExtract(false);

        String prompt = "提取实体：文本";
        String content = "{\"entities\":[]}";

        when(llmClient.complete(eq(prompt))).thenReturn(content);

        String result = cacheService.completeWithCache(prompt, "default", "extract", "chunk-001");

        assertEquals(content, result);
        verify(llmClient).complete(eq(prompt));
        assertTrue(cacheService.store().isEmpty());
    }

    @Test
    @DisplayName("enableForExtract=false 不影响非default模式缓存")
    void shouldCacheNonDefaultModeWhenExtractCacheDisabled() {
        props.getCache().setEnableForExtract(false);
        props.getCache().setEnabled(true);

        String prompt = "提取关键词";
        String content = "[\"test\"]";

        when(llmClient.complete(eq(prompt))).thenReturn(content);

        String result = cacheService.completeWithCache(prompt, "local", "keywords", null);

        assertEquals(content, result);
        assertFalse(cacheService.store().isEmpty());
    }

    @Test
    @DisplayName("LLM返回null时不写入缓存")
    void shouldNotCacheNullContent() {
        String prompt = "提取实体";
        when(llmClient.complete(eq(prompt))).thenReturn(null);

        String result = cacheService.completeWithCache(prompt, "default", "extract", "chunk-001");

        assertNull(result);
        assertTrue(cacheService.store().isEmpty());
    }

    @Test
    @DisplayName("LLM返回空字符串时不写入缓存")
    void shouldNotCacheEmptyContent() {
        String prompt = "提取实体";
        when(llmClient.complete(eq(prompt))).thenReturn("");

        String result = cacheService.completeWithCache(prompt, "default", "extract", "chunk-001");

        assertEquals("", result);
        assertTrue(cacheService.store().isEmpty());
    }

    @Test
    @DisplayName("缓存条目字段正确 - mode/cacheType/chunkId/prompt/content")
    void shouldStoreCorrectEntryFields() {
        String prompt = "提取实体：chunk-XYZ";
        String content = "{\"entities\":[{\"name\":\"王熙凤\"}]}";
        String chunkId = "chunk-042";

        when(llmClient.complete(eq(prompt))).thenReturn(content);

        cacheService.completeWithCache(prompt, "default", "extract", chunkId);

        CacheEntry entry = cacheService.store().values().iterator().next();
        assertEquals("default", entry.getMode());
        assertEquals("extract", entry.getCacheType());
        assertEquals(chunkId, entry.getChunkId());
        assertEquals(content, entry.getContent());
        assertEquals(prompt, entry.getPrompt());
    }

    @Test
    @DisplayName("clearCache 清空所有缓存")
    void shouldClearAllCache() {
        String prompt = "提取实体";
        when(llmClient.complete(anyString())).thenReturn("{\"entities\":[]}");

        cacheService.completeWithCache(prompt, "default", "extract", "chunk-001");
        assertFalse(cacheService.store().isEmpty());

        cacheService.clearCache();
        assertTrue(cacheService.store().isEmpty());
    }

    @Test
    @DisplayName("完整场景 - 3个chunk中第2个命中缓存，其余调LLM")
    void scenarioThreeChunksOneHits() {
        String prompt1 = "提取实体：段落一";
        String prompt2 = "提取实体：段落二";
        String prompt3 = "提取实体：段落三";
        String content1 = "{\"entities\":[{\"name\":\"Entity1\"}]}";
        String content2 = "{\"entities\":[{\"name\":\"Entity2\"}]}";
        String content3 = "{\"entities\":[{\"name\":\"Entity3\"}]}";

        when(llmClient.complete(eq(prompt1))).thenReturn(content1);
        when(llmClient.complete(eq(prompt2))).thenReturn(content2);
        when(llmClient.complete(eq(prompt3))).thenReturn(content3);

        String r1 = cacheService.completeWithCache(prompt1, "default", "extract", "chunk-001");
        String r2 = cacheService.completeWithCache(prompt2, "default", "extract", "chunk-002");
        // prompt1已缓存，重新调同prompt1不会调LLM
        cacheService.completeWithCache(prompt1, "default", "extract", "chunk-001");
        String r3 = cacheService.completeWithCache(prompt3, "default", "extract", "chunk-003");

        assertEquals(content1, r1);
        assertEquals(content2, r2);
        assertEquals(content3, r3);
        verify(llmClient, times(1)).complete(eq(prompt1));
        verify(llmClient, times(1)).complete(eq(prompt2));
        verify(llmClient, times(1)).complete(eq(prompt3));
    }

    @Test
    @DisplayName("重新导入同一文档 - 全部缓存命中，0次LLM调用")
    void scenarioReimportAllCacheHit() {
        String prompt1 = "提取实体：红叶题诗第一回";
        String prompt2 = "提取实体：红叶题诗第二回";
        String prompt3 = "提取实体：红叶题诗第三回";
        String content1 = "{\"entities\":[{\"name\":\"崔郊\"}]}";
        String content2 = "{\"entities\":[{\"name\":\"府尹\"}]}";
        String content3 = "{\"entities\":[{\"name\":\"红叶\"}]}";

        when(llmClient.complete(eq(prompt1))).thenReturn(content1);
        when(llmClient.complete(eq(prompt2))).thenReturn(content2);
        when(llmClient.complete(eq(prompt3))).thenReturn(content3);

        // 第一次导入：3次LLM调用
        cacheService.completeWithCache(prompt1, "default", "extract", "c1");
        cacheService.completeWithCache(prompt2, "default", "extract", "c2");
        cacheService.completeWithCache(prompt3, "default", "extract", "c3");
        verify(llmClient, times(3)).complete(anyString());

        reset(llmClient);

        // 第二次导入：全部命中缓存，0次LLM调用
        String r1 = cacheService.completeWithCache(prompt1, "default", "extract", "c1");
        String r2 = cacheService.completeWithCache(prompt2, "default", "extract", "c2");
        String r3 = cacheService.completeWithCache(prompt3, "default", "extract", "c3");

        assertEquals(content1, r1);
        assertEquals(content2, r2);
        assertEquals(content3, r3);
        verify(llmClient, never()).complete(anyString());
    }
}
