package com.github.lightrag;

import com.github.lightrag.llm.LlmClient;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.Test;

@Slf4j
public class LlmOutputDebugTest {

    @Test
    void testLlmOutputWithFullPrompt() {
        String baseUrl = "https://api.siliconflow.cn/v1";
        String apiKey = "sk-cyqugqukxovbhdefsayegwjzohbtshcclshrodqcnkjfliux";
        String model = "Qwen/Qwen2.5-7B-Instruct";

        LlmClient llm = new LlmClient(baseUrl, apiKey, model);

        String td = "|||";
        String cd = "COMPLETE";
        String text = "布鲁克斯定律指出：向进度落后的项目中增加人手，只会使进度更加落后。外科手术队伍包括外科医生、副手、管理员、编辑等角色。";

        String prompt = """
                ---Role---
                You are a Knowledge Graph Specialist responsible for extracting entities and relationships from the input text.
                
                ---Instructions---
                1. Entity Extraction:
                   - Format: entity{TD}entity_name{TD}entity_type{TD}entity_description
                   - entity_type options: Person, Organization, Event, Concept, Method, Content, Artifact
                
                2. Relationship Extraction:
                   - Format: relation{TD}source_entity{TD}target_entity{TD}relationship_keywords{TD}relationship_description
                   - Keywords separated by comma, do NOT use {TD} within keywords
                
                3. Output all entities first, then relationships.
                4. Treat relationships as undirected.
                5. Output in Chinese.
                6. End with {CD}
                
                ---Examples---
                Entity_types: [Person, Organization, Location, Event, Concept, Method, Content, Artifact]
                Text: Stock markets faced a sharp downturn today. Nexon Technologies saw its stock plummet by 7.8%.
                Output:
                entity{TD}Nexon Technologies{TD}organization{TD}Nexon Technologies is a tech company that saw its stock decline by 7.8%.
                entity{TD}Market Selloff{TD}event{TD}Market selloff refers to significant decline in stock values.
                relation{TD}Nexon Technologies{TD}Market Selloff{TD}company impact, stock decline{TD}Nexon Technologies' stock decline contributed to the market selloff.
                {CD}
                
                ---Task---
                Extract entities and relationships from the following text. Output only the extracted list, no explanations.
                
                Text:
                {TEXT}
                
                Output:
                """.replace("{TD}", td).replace("{CD}", cd).replace("{TEXT}", text);

        log.info("[kxj: 完整prompt长度={}]", prompt.length());
        String output = llm.complete(prompt);
        log.info("[kxj: LLM输出长度={}]", output.length());
        log.info("[kxj: LLM输出=\n{}]", output);

        // 统计解析结果
        int entityCount = 0, relationCount = 0;
        for (String line : output.split("\n")) {
            line = line.trim();
            if (line.startsWith("entity" + td)) entityCount++;
            else if (line.startsWith("relation" + td)) relationCount++;
        }
        log.info("[kxj: 解析结果 - 实体:{} 关系:{}]", entityCount, relationCount);
    }
}
