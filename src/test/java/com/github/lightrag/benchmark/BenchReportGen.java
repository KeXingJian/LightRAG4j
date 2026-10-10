package com.github.lightrag.benchmark;

import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.Test;

/**
 * 报告生成入口: 汇总 target/bench/*.json → report.md
 *   mvn test -Dtest=BenchReportGen
 */
@Slf4j
public class BenchReportGen {

    @Test
    void generate() {
        BenchmarkReporter.generate();
    }
}
