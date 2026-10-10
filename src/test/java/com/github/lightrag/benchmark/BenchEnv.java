package com.github.lightrag.benchmark;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * 基准环境探测: 检查外部服务是否可用,用于 @EnabledIf 条件跳过
 */
public final class BenchEnv {

    private BenchEnv() {
    }

    public static boolean isReachable(String host, int port) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, port), 1000);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** Neo4j bolt 端口 7687 */
    public static boolean neo4jUp() {
        return isReachable("localhost", 7687);
    }

    /** Qdrant http 端口 6333 */
    public static boolean qdrantUp() {
        return isReachable("localhost", 6333);
    }
}
