package com.github.lightrag.prompt;

/**
 * LightRAG核心提示词模板 - 对齐港大原版
 * 实体/关系提取使用 Tuple 格式（<|#|>分隔符），关键词提取保持 JSON 格式
 */
public final class Prompts {

    private Prompts() {
    }

    private static final String DEFAULT_ENTITY_TYPES =
            "Person, Organization, Location, Event, Concept, Method, Content, Artifact";

    /**
     * Tuple字段分隔符: <|#|>
     */
    public static final String TUPLE_DELIMITER = "<|#|>";
    /**
     * 提取完成标记: <|COMPLETE|>
     */
    public static final String COMPLETION_DELIMITER = "<|COMPLETE|>";

    /**
     * 图构建Prompt - Tuple格式输出（对齐港大原版 entity_extraction prompt）
     * <p>
     * 输出格式：每行一个实体或关系，字段用 <|#|> 分隔，末尾输出 <|COMPLETE|> 标记完成。
     * 实体: entity<|#|>名称<|#|>类型<|#|>描述
     * 关系: relation<|#|>源实体<|#|>目标实体<|#|>关键词<|#|>描述
     */

    /*
        ---角色---
        您是一位知识图谱专家，负责从输入文本中提取实体及其关系。
        ---说明---
        1. **实体提取与输出：**
        * **识别：** 在输入文本中识别出定义清晰且有意义的实体。
        * **实体详情：** 对于每个已识别的实体，提取以下信息：
        * `entity_name`：实体的名称。如果实体名称不区分大小写，则将每个重要单词的首字母大写（标题大小写）。确保整个提取过程中**命名一致**。
        * `entity_type`：使用以下类型之一对实体进行分类：`{ET}`。如果提供的实体类型均不适用，则不要添加新的实体类型，并将其归类为“其他”。
        * `entity_description`：*仅*根据输入文本中的信息，提供对实体属性和活动的简洁而全面的描述。
        * **输出格式 - 实体：** 每个实体共输出 4 个字段，以 `{TD}` 分隔，每行一个字段。第一个字段*必须*是字符串 `entity`。
        * 格式：`entity{TD}entity_name{TD}entity_type{TD}entity_description`
        2. **关系抽取与输出：**
        * **识别：** 识别先前抽取的实体之间直接、清晰且有意义的关系。
        * **关系详情：** 对于每个关系，抽取以下字段：
        * `source_entity`：源实体的名称。确保与实体抽取**命名一致**。
        * `target_entity`：目标实体的名称。确保与实体抽取**命名一致**。
        * `relationship_keywords`：一个或多个概括关系总体性质的高级关键词。此字段中的多个关键词必须用逗号 `,` 分隔。**请勿使用 `{TD}` 分隔此字段中的多个关键词。**
        * `relationship_description`：对源实体和目标实体之间关系性质的简要说明，并提供它们之间联系的清晰理由。
        * **输出格式 - 关系：** 每个关系共输出 5 个字段，以 `{TD}` 分隔，每行显示一个字段。第一个字段*必须*是字符串 `relation`。
        * 格式：`relation{TD}source_entity{TD}target_entity{TD}relationship_keywords{TD}relationship_description`
        3. **分隔符使用规范：**
        * `{TD}` 是一个完整的原子标记，**不得填充任何内容**。它仅用作字段分隔符。
        * **错误示例：** `entity{TD}Tokyo<|location|>Tokyo is the capital of Japan.`
        * **正确示例：** `entity{TD}Tokyo{TD}location{TD}Tokyo is the capital of Japan.`
        4. **关系方向与重复：**
        * 除非另有明确说明，否则所有关系均视为**无向**关系。交换无向关系的源实体和目标实体并不构成新的关系。
        * 避免输出重复的关系。
        5. **输出顺序与优先级：**
        * 首先输出所有提取的实体，然后输出所有提取的关系。
        * 在关系列表中，优先输出对输入文本核心含义**最为重要**的关系。
        6. **上下文与客观性：**
        * 确保所有实体名称和描述均使用**第三人称**。
        * 明确指出主语或宾语；**避免使用代词**，例如“这篇文章”、“这篇论文”、“我们公司”、“我”、“你”和“他/她”。
        7. **语言与专有名词：**
        * 所有输出（实体名称、关键词和描述）必须使用 `{LANG}` 编写。
        * 如果不存在恰当且被广泛接受的翻译，或者翻译会造成歧义，则专有名词（例如，人名、地名、组织名称）应保留其原始语言。
        8. **完成信号：** 仅当所有实体和关系都已按照所有标准完全提取并输出后，才输出字符串 `{CD}`。
        ---示例---
        文本：“股市遭遇暴跌。Nexon Technologies 的股价暴跌了 7.8%。”
        输出：
        实体{TD}Nexon Technologies{TD}组织{TD}一家科技公司，在业绩令人失望后，其股价下跌了 7.8%。
        实体{TD}市场抛售{TD}事件{TD}由于投资者担忧，股价大幅下跌。
        关系{TD}Nexon Technologies{TD}市场抛售{TD}公司影响，股价下跌{TD}Nexon Technologies 的股价下跌加剧了整体市场的抛售。
        {CD}
        文本：“在东京举行的世界田径锦标赛上，诺亚·卡特使用碳纤维钉鞋打破了 100 米短跑纪录。”
        输出：
        实体{TD}世界田径锦标赛{TD}事件{TD}一项汇聚顶尖田径运动员的全球性体育赛事。
        实体{TD}东京{TD}地点{TD}世界田径锦标赛的举办城市。
        实体{TD}诺亚·卡特{TD}人物{TD}一位在世锦赛上创造了100米短跑新纪录的短跑运动员
        实体{TD}100米短跑纪录{TD}概念{TD}诺亚·卡特最近打破的田径运动标杆。
        实体{TD}碳纤维钉鞋{TD}产品{TD}一种先进的短跑鞋，可提供更高的速度和抓地力。
        关系{TD}世界田径锦标赛{TD}东京{TD}赛事地点，比赛{TD}世界田径锦标赛在东京举办。
        关系{TD}诺亚·卡特{TD}100米短跑纪录{TD}运动员成就，破纪录{TD}诺亚·卡特在世锦赛上创造了100米短跑新纪录。
        关系{TD}诺亚·卡特{TD}碳纤维钉鞋{TD}运动装备，性能{TD}诺亚·卡特使用碳纤维钉鞋来提升运动表现。
        {CD}
        ---任务---
        从下方输入文本中提取实体和关系。
        ---说明---
        1. **严格遵守格式：** 请严格遵守上述实体和关系列表的所有格式要求，包括输出顺序、字段分隔符和专有名词处理。
        2. **仅输出内容：** 仅输出提取的实体和关系列表。请勿在列表前后添加任何介绍性或总结性评论、解释或其他文本。
        3. **完成信号：** 在所有相关实体和关系提取并显示后，输出 `{CD}` 作为最后一行。
        4. **输出语言：** 请确保输出语言为 {LANG}。专有名词必须保留其原始语言，不得翻译。
        ---待处理数据---
        <Entity_types>
        [{ET}]
        <输入文本>
        ```
        {text}
        ```
        <输出>
    */
    public static String graphConstruct(String text, String entityTypes, String language) {
        String et = entityTypes != null ? entityTypes : DEFAULT_ENTITY_TYPES;
        String lang = language != null ? language : "Chinese";

        return """
                ---Role---
                You are a Knowledge Graph Specialist responsible for extracting entities and relationships from the input text.
                \s
                ---Instructions---
                1.  **Entity Extraction & Output:**
                    *   **Identification:** Identify clearly defined and meaningful entities in the input text.
                    *   **Entity Details:** For each identified entity, extract the following information:
                        *   `entity_name`: The name of the entity. If the entity name is case-insensitive, capitalize the first letter of each significant word (title case). Ensure **consistent naming** across the entire extraction process.
                        *   `entity_type`: Categorize the entity using one of the following types: `{ET}`. If none of the provided entity types apply, do not add new entity type and classify it as `Other`.
                        *   `entity_description`: Provide a concise yet comprehensive description of the entity's attributes and activities, based *solely* on the information present in the input text.
                    *   **Output Format - Entities:** Output a total of 4 fields for each entity, delimited by `{TD}`, on a single line. The first field *must* be the literal string `entity`.
                        *   Format: `entity{TD}entity_name{TD}entity_type{TD}entity_description`
                \s
                2.  **Relationship Extraction & Output:**
                    *   **Identification:** Identify direct, clearly stated, and meaningful relationships between previously extracted entities.
                    *   **Relationship Details:** For each relationship, extract the following fields:
                        *   `source_entity`: The name of the source entity. Ensure **consistent naming** with entity extraction.
                        *   `target_entity`: The name of the target entity. Ensure **consistent naming** with entity extraction.
                        *   `relationship_keywords`: One or more high-level keywords summarizing the overarching nature of the relationship. Multiple keywords within this field must be separated by a comma `,`. **DO NOT use `{TD}` for separating multiple keywords within this field.**
                        *   `relationship_description`: A concise explanation of the nature of the relationship between the source and target entities, providing a clear rationale for their connection.
                    *   **Output Format - Relationships:** Output a total of 5 fields for each relationship, delimited by `{TD}`, on a single line. The first field *must* be the literal string `relation`.
                        *   Format: `relation{TD}source_entity{TD}target_entity{TD}relationship_keywords{TD}relationship_description`
                \s
                3.  **Delimiter Usage Protocol:**
                    *   The `{TD}` is a complete, atomic marker and **must not be filled with content**. It serves strictly as a field separator.
                    *   **Incorrect Example:** `entity{TD}Tokyo<|location|>Tokyo is the capital of Japan.`
                    *   **Correct Example:** `entity{TD}Tokyo{TD}location{TD}Tokyo is the capital of Japan.`
                \s
                4.  **Relationship Direction & Duplication:**
                    *   Treat all relationships as **undirected** unless explicitly stated otherwise. Swapping the source and target entities for an undirected relationship does not constitute a new relationship.
                    *   Avoid outputting duplicate relationships.
                \s
                5.  **Output Order & Prioritization:**
                    *   Output all extracted entities first, followed by all extracted relationships.
                    *   Within the list of relationships, prioritize and output those relationships that are **most significant** to the core meaning of the input text first.
                \s
                6.  **Context & Objectivity:**
                    *   Ensure all entity names and descriptions are written in the **third person**.
                    *   Explicitly name the subject or object; **avoid using pronouns** such as `this article`, `this paper`, `our company`, `I`, `you`, and `he/she`.
                \s
                7.  **Language & Proper Nouns:**
                    *   The entire output (entity names, keywords, and descriptions) must be written in `{LANG}`.
                    *   Proper nouns (e.g., personal names, place names, organization names) should be retained in their original language if a proper, widely accepted translation is not available or would cause ambiguity.
                \s
                8.  **Completion Signal:** Output the literal string `{CD}` only after all entities and relationships, following all criteria, have been completely extracted and outputted.
                \s
                ---Examples---
                Text: "Stock markets faced a sharp downturn. Nexon Technologies saw its stock plummet by 7.8%."
                Output:
                entity{TD}Nexon Technologies{TD}organization{TD}A tech company whose stock declined by 7.8% after disappointing earnings.
                entity{TD}Market Selloff{TD}event{TD}Significant decline in stock values due to investor concerns.
                relation{TD}Nexon Technologies{TD}Market Selloff{TD}company impact, stock decline{TD}Nexon Technologies' stock decline contributed to the broader market selloff.
                {CD}
                \s
                Text: "At the World Athletics Championship in Tokyo, Noah Carter broke the 100m sprint record using carbon-fiber spikes."
                Output:
                entity{TD}World Athletics Championship{TD}event{TD}A global sports competition featuring top athletes in track and field.
                entity{TD}Tokyo{TD}location{TD}The host city of the World Athletics Championship.
                entity{TD}Noah Carter{TD}person{TD}A sprinter who set a new 100m sprint record at the championship.
                entity{TD}100m Sprint Record{TD}concept{TD}A benchmark in athletics recently broken by Noah Carter.
                entity{TD}Carbon-Fiber Spikes{TD}artifact{TD}Advanced sprinting shoes providing enhanced speed and traction.
                relation{TD}World Athletics Championship{TD}Tokyo{TD}event location, competition{TD}The World Athletics Championship is hosted in Tokyo.
                relation{TD}Noah Carter{TD}100m Sprint Record{TD}athlete achievement, record-breaking{TD}Noah Carter set a new 100m sprint record at the championship.
                relation{TD}Noah Carter{TD}Carbon-Fiber Spikes{TD}athletic equipment, performance{TD}Noah Carter used carbon-fiber spikes to enhance performance.
                {CD}
                \s
                ---Task---
                Extract entities and relationships from the input text below.
                \s
                ---Instructions---
                1.  **Strict Adherence to Format:** Strictly adhere to all format requirements for entity and relationship lists, including output order, field delimiters, and proper noun handling, as specified above.
                2.  **Output Content Only:** Output *only* the extracted list of entities and relationships. Do not include any introductory or concluding remarks, explanations, or additional text before or after the list.
                3.  **Completion Signal:** Output `{CD}` as the final line after all relevant entities and relationships have been extracted and presented.
                4.  **Output Language:** Ensure the output language is {LANG}. Proper nouns must be kept in their original language and not translated.
                \s
                ---Data to be Processed---
                <Entity_types>
                [{ET}]
                \s
                <Input Text>
                ```
                {text}
                ```
                \s
                <Output>
                """
                .replace("{ET}", et)
                .replace("{LANG}", lang)
                .replace("{TD}", TUPLE_DELIMITER)
                .replace("{CD}", COMPLETION_DELIMITER)
                .replace("{text}", text);
    }

    /**
     * 关键词提取Prompt - Tuple格式输出
     * <p>
     * 输出格式: 两行，类型和关键词列表用 <|#|> 分隔
     * high<|#|>关键词1, 关键词2, ...
     * low<|#|>关键词1, 关键词2, ...
     */
    /*
        ---角色---
        您是 RAG 系统的关键词提取专家。
        ---目标---
        给定用户查询，提取两种类型的关键词：
        1. 高层次关键词：概括性概念、主题、核心意图
        2. 低层次关键词：具体实体、专有名词、具体细节
        ---说明---
        1. 严格输出两行。第一行 high_level_keywords，第二行 low_level_keywords。
        2. 每行格式: high<|#|>关键词1, 关键词2, ... 或 low<|#|>关键词1, 关键词2, ...
        3. 行内多个关键词必须用逗号 `,` 分隔，不得用 <|#|> 分隔关键词。
        4. 所有关键词必须使用 {LANG} 语言。专有名词请保留原文。
        5. 关键词应尽可能使用简洁的短语，而非单个单词。
        6. 请勿在两行之外添加任何解释性文本、Markdown 代码块或其他内容。
        ---示例---
        查询："国际贸易如何影响全球经济稳定？"
        输出：
        high<|#|>国际贸易, 全球经济稳定, 经济影响
        low<|#|>贸易协定, 关税, 货币兑换, 进口, 出口
        查询："森林砍伐对生物多样性的环境影响是什么？"
        输出：
        high<|#|>环境影响, 森林砍伐, 生物多样性丧失
        low<|#|>物种灭绝, 栖息地破坏, 碳排放, 雨林, 生态系统
        ---真实数据---
        用户查询：{QUERY}
        ---输出---
        输出：
    */
    public static String keywordsExtract(String query, String language) {
        String lang = language != null ? language : "Chinese";
        return """
                ---Role---
                You are an expert keyword extractor for a RAG system.
                \s
                ---Goal---
                Given a user query, extract two types of keywords:
                1. high_level_keywords: overarching concepts, themes, core intent
                2. low_level_keywords: specific entities, proper nouns, concrete details
                \s
                ---Instructions---
                1. Output exactly two lines. First line for high_level_keywords, second line for low_level_keywords.
                2. Each line format: `high{TD}keyword1, keyword2, ...` or `low{TD}keyword1, keyword2, ...`
                3. Multiple keywords MUST be separated by comma `,` within each line. DO NOT use `{TD}` for separating keywords.
                4. All keywords MUST be in {LANG}. Keep proper nouns in original language.
                5. Keywords should be concise phrases, not single words when possible.
                6. No explanatory text, markdown fences, or other content outside the two lines.
                \s
                ---Examples---
                Query: "How does international trade influence global economic stability?"
                Output:
                high{TD}International trade, Global economic stability, Economic impact
                low{TD}Trade agreements, Tariffs, Currency exchange, Imports, Exports
                \s
                Query: "What are the environmental consequences of deforestation on biodiversity?"
                Output:
                high{TD}Environmental consequences, Deforestation, Biodiversity loss
                low{TD}Species extinction, Habitat destruction, Carbon emissions, Rainforest, Ecosystem
                \s
                ---Real Data---
                User Query: {QUERY}
                \s
                ---Output---
                Output:
                """
                .replace("{LANG}", lang)
                .replace("{TD}", TUPLE_DELIMITER)
                .replace("{QUERY}", query);
    }

    /**
     * 增量Gleaning提取Prompt - 查漏补缺
     * <p>
     * 在首次提取后，让LLM带着上一轮的提取结果再扫一遍原文，找出遗漏或格式不当的实体/关系。
     * 对齐港大原版 entity_continue_extraction_user_prompt
     */
    /*
        ---Task---
        Based on the last extraction task, identify and extract any **missed or incorrectly formatted**
        entities and relationships from the input text.

        ---Previously Extracted---
        {PREV}

        ---Instructions---
        1. **Do NOT** re-output entities and relationships that were correctly and fully extracted above.
        2. If an entity or relationship was **missed** in the last task, extract and output it now.
        3. Output format: entity{TD}name{TD}type{TD}description and relation{TD}source{TD}target{TD}keywords{TD}description
        4. Output *only* the extracted list. No introductory or concluding remarks.
        5. Completion signal: {CD} as the final line.
        6. Output language: {LANG}. Proper nouns in original language.
        {ENTYT}

        <Input Text>
        ```
        {TEXT}
        ```
        <Output>
     */
    public static String entityContinueExtraction(String previousResult, String text, String entityTypes, String language) {
        String et = entityTypes != null ? entityTypes : DEFAULT_ENTITY_TYPES;
        String lang = language != null ? language : "Chinese";

        return """
                ---Task---
                Based on the last extraction task, identify and extract any **missed or incorrectly formatted** entities and relationships from the input text.
                \s
                ---Previously Extracted---
                {PREV}
                \s
                ---Instructions---
                1.  **Do NOT** re-output entities and relationships that were correctly and fully extracted above.
                2.  If an entity or relationship was **missed** in the last task, extract and output it now according to the system format.
                3.  If an entity or relationship was **truncated, had missing fields, or was otherwise incorrectly formatted** in the last task, re-output the *corrected and complete* version.
                4.  **Output Format - Entities:** Output a total of 4 fields for each entity, delimited by `{TD}`, on a single line. The first field *must* be the literal string `entity`.
                5.  **Output Format - Relationships:** Output a total of 5 fields for each relationship, delimited by `{TD}`, on a single line. The first field *must* be the literal string `relation`.
                6.  **Output Content Only:** Output *only* the extracted list. Do not include any introductory or concluding remarks.
                7.  **Completion Signal:** Output `{CD}` as the final line after all missing or corrected entities and relationships have been extracted.
                8.  **Output Language:** Ensure the output language is {LANG}. Proper nouns must be kept in their original language.
                9.  **Entity Types:** [{ET}]
                \s
                <Input Text>
                ```
                {TEXT}
                ```
                \s
                <Output>
                """
                .replace("{PREV}", previousResult)
                .replace("{TEXT}", text)
                .replace("{ET}", et)
                .replace("{LANG}", lang)
                .replace("{TD}", TUPLE_DELIMITER)
                .replace("{CD}", COMPLETION_DELIMITER);
    }

    /**
     * 答案生成Prompt
     * <p>
     * 基于给定上下文回答用户问题，仅使用上下文信息，信息不足时明确告知。
     */
     /*
       ---角色---
       您是一位乐于助人的助手，根据提供的上下文回答问题。
       ---任务---
       请仅使用提供的上下文信息回答以下问题。
       如果上下文信息不足，请明确说明。
       请提供完整准确的答案。
       ---上下文---
       {上下文}
       ---问题---
       {查询}
       ---答案---
    */
    public static String answerGenerate(String query, String context) {
        return """
                ---Role---
                You are a helpful assistant that answers questions based on the provided context.
                \s
                ---Task---
                Answer the following question using only the information in the provided context.
                If the context does not contain enough information, say so clearly.
                Provide a comprehensive and accurate answer.
                \s
                ---Context---
                {CONTEXT}
                \s
                ---Question---
                {QUERY}
                \s
                ---Answer---
                """
                .replace("{CONTEXT}", context)
                .replace("{QUERY}", query);
    }
}
