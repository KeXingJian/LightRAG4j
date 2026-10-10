package com.github.lightrag.benchmark.l0;

import com.github.lightrag.benchmark.BenchmarkReporter;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.Test;

/**
 * L0 聚合入口: 一条命令跑全部纯 JVM 基准并生成报告
 *   mvn test -Dtest=L0BenchSuite
 * CI 可跑,无需外部服务
 */
@Slf4j
public class L0BenchSuite {

    private final UtilsBench utilsBench = new UtilsBench();
    private final RrfFusionBench rrfBench = new RrfFusionBench();
    private final TupleParserBench tupleParserBench = new TupleParserBench();
    private final SemanticChunkerBench semanticChunkerBench = new SemanticChunkerBench();

    @Test
    void runAll() throws Exception {
        log.info("[kxj: L0基准套件启动 - 全部纯JVM,无外部依赖]");
        // Utils
        utilsBench.cosineSimilarity_1024d();
        utilsBench.containsChinese();
        // RRF
        rrfBench.fuseEntities_3routes_50each();
        rrfBench.fuseRelations_3routes_50each();
        // TupleParser (依赖 @BeforeAll 静态初始化,已由构造保证)
        tupleParserBench.parseTuple_standard();
        tupleParserBench.parseTuple_damaged();
        // SemanticChunker
        semanticChunkerBench.chunk_5KB();
        semanticChunkerBench.chunk_100KB();
        // 汇总报告
        BenchmarkReporter.generate();
        log.info("[kxj: L0基准套件完成,报告已生成于 target/bench/report.md]");
    }
}
