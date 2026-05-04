package com.github.lightrag;

import com.github.lightrag.prompt.Prompts;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.Test;

@Slf4j
public class PromptDebugTest {

    @Test
    void testPromptLength() {
        String text = "布鲁克斯定律指出：向进度落后的项目中增加人手，只会使进度更加落后。";
        String prompt = Prompts.graphConstruct(text, "Person, Organization, Event, Concept", "Chinese");
        log.info("[kxj: Prompt总长度={}]", prompt.length());
        log.info("[kxj: Prompt前500字符={}]", prompt.substring(0, Math.min(500, prompt.length())));
        log.info("[kxj: Prompt最后200字符={}]", prompt.substring(Math.max(0, prompt.length()-200)));
    }
}
