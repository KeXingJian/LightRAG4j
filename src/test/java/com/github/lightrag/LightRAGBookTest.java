package com.github.lightrag;

import com.github.lightrag.service.LightRAGService;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;


/**
 * 以《人月神话》作为测试文档的集成测试
 */
@Slf4j
@SpringBootTest
public class LightRAGBookTest {

    @Autowired
    private LightRAGService ragService;

    @Test
    void testQuery_BrooksLaw() {
        String answer = ragService.query("什么是布鲁克斯定律(Brooks' Law)？","hybrid");
        log.info("[kxj: 查询结果 - 布鲁克斯定律]\n{}", answer);
    }

    @Test
    void testQuery_SilverBullet() {
        String answer = ragService.query("《人月神话》中为什么说没有银弹(No Silver Bullet)？","hybrid");
        log.info("[kxj: 查询结果 - 没有银弹]\n{}", answer);
    }

    @Test
    void testQuery_SurgicalTeam() {
        String answer = ragService.query("外科手术队伍(Surgical Team)的组织结构是怎样的？","hybrid");
        log.info("[kxj: 查询结果 - 外科手术队伍]\n{}", answer);
    }

    @Test
    void testQuery_TarPit() {
        String answer = ragService.query("什么是焦油坑(Tar Pit)？它对软件工程有什么启示？","hybrid");
        log.info("[kxj: 查询结果 - 焦油坑]\n{}", answer);
    }

    @Test
    void testQuery_WhyBabelFailed() {
        String answer = ragService.query("为什么巴比伦塔会失败？通信在大型项目中起什么作用？","hybrid");
        log.info("[kxj: 查询结果 - 巴比伦塔]\n{}", answer);
    }

}
