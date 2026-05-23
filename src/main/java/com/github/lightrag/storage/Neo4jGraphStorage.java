package com.github.lightrag.storage;

import com.github.lightrag.model.Chunk;
import com.github.lightrag.model.Entity;
import com.github.lightrag.model.Relation;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.neo4j.driver.*;
import org.neo4j.driver.types.Node;

import java.util.*;
import java.util.stream.Collectors;

/**
 * Neo4j图存储实现
 */
@Slf4j
@RequiredArgsConstructor
public class Neo4jGraphStorage implements AutoCloseable {

    private final Driver driver;

    public void initSchema() {
        try (Session session = driver.session()) {
            session.run("CREATE CONSTRAINT entity_name IF NOT EXISTS FOR (e:Entity) REQUIRE e.name IS UNIQUE");
            session.run("CREATE CONSTRAINT chunk_id IF NOT EXISTS FOR (c:Chunk) REQUIRE c.id IS UNIQUE");
            log.info("[kxj: Neo4j schema初始化完成]");
        }
        initFulltextIndexes();
    }

    private void initFulltextIndexes() {
        try (Session session = driver.session()) {
            createFulltextIndexIfMissing(session, "entityFulltext",
                "CREATE FULLTEXT INDEX entityFulltext IF NOT EXISTS FOR (n:Entity) ON EACH [n.name, n.description]");
            createFulltextIndexIfMissing(session, "relationFulltext",
                "CREATE FULLTEXT INDEX relationFulltext IF NOT EXISTS FOR ()-[r:RELATES_TO]-() ON EACH [r.description]");
            createFulltextIndexIfMissing(session, "chunkFulltext",
                "CREATE FULLTEXT INDEX chunkFulltext IF NOT EXISTS FOR (n:Chunk) ON EACH [n.content]");
        }
    }

    private void createFulltextIndexIfMissing(Session session, String indexName, String createCypher) {
        try {
            boolean exists = session.run("SHOW FULLTEXT INDEXES WHERE name = $name",
                Map.of("name", indexName)).hasNext();
            if (!exists) {
                session.run(createCypher).consume();
                log.info("[kxj: Neo4j 全文索引 {} 创建成功]", indexName);
            } else {
                log.info("[kxj: Neo4j 全文索引 {} 已存在]", indexName);
            }
        } catch (Exception e) {
            log.error("[kxj: Neo4j 全文索引 {} 创建失败]", indexName, e);
            throw new RuntimeException("Neo4j 全文索引创建失败: " + indexName, e);
        }
    }

    /**
     * 全文检索实体 (Neo4j fulltext index)
     */
    public List<Entity> searchEntitiesFulltext(String queryText, int topK) {
        long start = System.currentTimeMillis();
        if (queryText == null || queryText.isBlank()) return Collections.emptyList();
        try (Session session = driver.session()) {
            Result result = session.run("""
                CALL db.index.fulltext.queryNodes('entityFulltext', $query) YIELD node, score
                RETURN node, score LIMIT $limit
                """, Map.of("query", queryText, "limit", topK));
            List<Entity> resultList = result.list(r -> toEntity(r.get("node").asNode()));
            log.info("[kxj: Neo4j searchEntitiesFulltext耗时{}ms, 返回{}个]", System.currentTimeMillis() - start, resultList.size());
            return resultList;
        }
    }

    /**
     * 全文检索关系 (Neo4j fulltext index)
     */
    public List<Relation> searchRelationsFulltext(String queryText, int topK) {
        long start = System.currentTimeMillis();
        if (queryText == null || queryText.isBlank()) return Collections.emptyList();
        try (Session session = driver.session()) {
            Result result = session.run("""
                CALL db.index.fulltext.queryRelationships('relationFulltext', $query) YIELD relationship, score
                RETURN relationship AS r, startNode(relationship).name AS src, endNode(relationship).name AS tgt, score LIMIT $limit
                """, Map.of("query", queryText, "limit", topK));
            List<Relation> resultList = result.list(this::toRelation);
            log.info("[kxj: Neo4j searchRelationsFulltext耗时{}ms, 返回{}个]", System.currentTimeMillis() - start, resultList.size());
            return resultList;
        }
    }

    /**
     * 全文检索文本块 (Neo4j fulltext index)
     */
    public List<Chunk> searchChunksFulltext(String queryText, int topK) {
        long start = System.currentTimeMillis();
        if (queryText == null || queryText.isBlank()) return Collections.emptyList();
        try (Session session = driver.session()) {
            Result result = session.run("""
                CALL db.index.fulltext.queryNodes('chunkFulltext', $query) YIELD node, score
                RETURN node, score LIMIT $limit
                """, Map.of("query", queryText, "limit", topK));
            List<Chunk> resultList = result.list(r -> Chunk.builder()
                .id(r.get("node").asNode().get("id").asString())
                .content(r.get("node").asNode().get("content").asString())
                .build());
            log.info("[kxj: Neo4j searchChunksFulltext耗时{}ms, 返回{}个]", System.currentTimeMillis() - start, resultList.size());
            return resultList;
        }
    }

    /**
     * 插入或更新实体 (去重: 同名合并description和sourceChunkIds)
     */
    public void upsertEntity(Entity entity) {
        long start = System.currentTimeMillis();
        try (Session session = driver.session()) {
            session.executeWriteWithoutResult(tx -> tx.run("""
                MERGE (e:Entity {name: $name})
                ON CREATE SET e.type = $type, e.description = $desc, e.sourceChunkIds = $chunkIds
                ON MATCH SET e.description = e.description + '\\n' + $desc,
                               e.sourceChunkIds = apoc.coll.toSet(e.sourceChunkIds + $chunkIds)
                """,
                Map.of(
                    "name", entity.getName(),
                    "type", entity.getType(),
                    "desc", entity.getDescription(),
                    "chunkIds", entity.getSourceChunkIds()
                )
            ));
            log.info("[kxj: Neo4j upsertEntity耗时{}ms, name={}]", System.currentTimeMillis() - start, entity.getName());
        }
    }

    /**
     * 插入或更新关系 (去重: 同source-target合并description和sourceChunkIds)
     */
    public void upsertRelation(Relation relation) {
        long start = System.currentTimeMillis();
        try (Session session = driver.session()) {
            session.executeWriteWithoutResult(tx -> tx.run("""
                MATCH (s:Entity {name: $source}), (t:Entity {name: $target})
                MERGE (s)-[r:RELATES_TO {target: $target}]->(t)
                ON CREATE SET r.description = $desc, r.keywords = $keywords, r.strength = $strength, r.sourceChunkIds = $chunkIds
                ON MATCH SET r.description = r.description + '\\n' + $desc,
                             r.keywords = apoc.coll.toSet(r.keywords + $keywords),
                             r.strength = CASE WHEN $strength > r.strength THEN $strength ELSE r.strength END,
                             r.sourceChunkIds = apoc.coll.toSet(r.sourceChunkIds + $chunkIds)
                """,
                Map.of(
                    "source", relation.getSource(),
                    "target", relation.getTarget(),
                    "desc", relation.getDescription(),
                    "keywords", relation.getKeywords(),
                    "strength", relation.getStrength(),
                    "chunkIds", relation.getSourceChunkIds()
                )
            ));
            log.info("[kxj: Neo4j upsertRelation耗时{}ms, {}->{}]", System.currentTimeMillis() - start, relation.getSource(), relation.getTarget());
        }
    }

    /**
     * 插入文本块
     */
    public void upsertChunk(Chunk chunk) {
        long start = System.currentTimeMillis();
        try (Session session = driver.session()) {
            session.executeWriteWithoutResult(tx -> tx.run("""
                MERGE (c:Chunk {id: $id})
                ON CREATE SET c.content = $content
                """,
                Map.of("id", chunk.getId(), "content", chunk.getContent())
            ));
            log.info("[kxj: Neo4j upsertChunk耗时{}ms, chunkId={}]", System.currentTimeMillis() - start, chunk.getId());
        }
    }



    /**
     * 建立Chunk到Entity的关联
     */
    public void linkChunkToEntity(String chunkId, String entityName) {
        long start = System.currentTimeMillis();
        try (Session session = driver.session()) {
            session.executeWriteWithoutResult(tx -> tx.run("""
                MATCH (c:Chunk {id: $chunkId}), (e:Entity {name: $entityName})
                MERGE (c)-[:HAS_ENTITY]->(e)
                """,
                Map.of("chunkId", chunkId, "entityName", entityName)
            ));
            log.info("[kxj: Neo4j linkChunkToEntity耗时{}ms]", System.currentTimeMillis() - start);
        }
    }

    /**
     * 批量按名称查询实体
     */
    public List<Entity> getEntitiesByNames(List<String> names) {
        long start = System.currentTimeMillis();
        if (names == null || names.isEmpty()) return Collections.emptyList();
        try (Session session = driver.session()) {
            Result result = session.run("""
                MATCH (e:Entity) WHERE e.name IN $names RETURN e
                """, Map.of("names", names));
            List<Entity> resultList = result.list(r -> toEntity(r.get("e").asNode()));
            log.info("[kxj: Neo4j getEntitiesByNames耗时{}ms, 查询{}个, 返回{}个]", System.currentTimeMillis() - start, names.size(), resultList.size());
            return resultList;
        }
    }

    /**
     * 批量按source-target查询关系
     */
    public List<Relation> getRelationsByPairs(List<String[]> pairs) {
        long start = System.currentTimeMillis();
        if (pairs == null || pairs.isEmpty()) return Collections.emptyList();
        List<Relation> all = new ArrayList<>();
        try (Session session = driver.session()) {
            for (String[] pair : pairs) {
                Result result = session.run("""
                    MATCH (s:Entity {name: $source})-[r:RELATES_TO]->(t:Entity {name: $target})
                    RETURN r, s.name AS src, t.name AS tgt
                    """, Map.of("source", pair[0], "target", pair[1]));
                if (result.hasNext()) {
                    all.add(toRelation(result.next()));
                }
            }
        }
        log.info("[kxj: Neo4j getRelationsByPairs耗时{}ms, 查询{}对, 返回{}个]", System.currentTimeMillis() - start, pairs.size(), all.size());
        return all;
    }


    /**
     * 低阶检索: 按实体名关键词匹配实体 (兜底方案，向量检索失败时使用)
     */
    public List<Entity> queryEntitiesByKeywords(List<String> keywords, int topK) {
        long start = System.currentTimeMillis();
        if (keywords == null || keywords.isEmpty()) return Collections.emptyList();
        try (Session session = driver.session()) {
            String regex = keywords.stream().map(k -> "(?i).*" + k + ".*").collect(Collectors.joining("|"));
            Result result = session.run("""
                MATCH (e:Entity)
                WHERE e.name =~ $regex
                RETURN e LIMIT $limit
                """, Map.of("regex", regex, "limit", topK));
            List<Entity> resultList = result.list(r -> toEntity(r.get("e").asNode()));
            log.info("[kxj: Neo4j queryEntitiesByKeywords耗时{}ms, 返回{}个]", System.currentTimeMillis() - start, resultList.size());
            return resultList;
        }
    }

    /**
     * 高阶检索: 按关键词匹配关系 (兜底方案)
     */
    public List<Relation> queryRelationsByKeywords(List<String> keywords, int topK) {
        long start = System.currentTimeMillis();
        if (keywords == null || keywords.isEmpty()) return Collections.emptyList();
        try (Session session = driver.session()) {
            List<Relation> all = new ArrayList<>();
            for (String kw : keywords) {
                Result result = session.run("""
                    MATCH (s:Entity)-[r:RELATES_TO]->(t:Entity)
                    WHERE ANY(k IN r.keywords WHERE k =~ $regex)
                    RETURN r, s.name AS src, t.name AS tgt LIMIT $limit
                    """, Map.of("regex", "(?i).*" + kw + ".*", "limit", topK));
                all.addAll(result.list(this::toRelation));
            }
            List<Relation> resultList = all.stream()
                .collect(Collectors.toMap(
                    r -> r.getSource() + "->" + r.getTarget(),
                    r -> r,
                    (a, b) -> a.getStrength() >= b.getStrength() ? a : b
                ))
                .values().stream().limit(topK).collect(Collectors.toList());
            log.info("[kxj: Neo4j queryRelationsByKeywords耗时{}ms, 返回{}个]", System.currentTimeMillis() - start, resultList.size());
            return resultList;
        }
    }

    /**
     * 获取一跳邻居实体和关系
     */
    public List<Entity> getNeighborEntities(List<String> entityNames) {
        long start = System.currentTimeMillis();
        if (entityNames == null || entityNames.isEmpty()) return Collections.emptyList();
        try (Session session = driver.session()) {
            Result result = session.run("""
                MATCH (e:Entity)-[:RELATES_TO]-(n:Entity)
                WHERE e.name IN $names AND NOT n.name IN $names
                RETURN DISTINCT n
                """, Map.of("names", entityNames));
            List<Entity> resultList = result.list(r -> toEntity(r.get("n").asNode()));
            log.info("[kxj: Neo4j getNeighborEntities耗时{}ms, 输入{}个, 返回{}个]", System.currentTimeMillis() - start, entityNames.size(), resultList.size());
            return resultList;
        }
    }

    public List<Relation> getNeighborRelations(List<String> entityNames) {
        long start = System.currentTimeMillis();
        if (entityNames == null || entityNames.isEmpty()) return Collections.emptyList();
        try (Session session = driver.session()) {
            Result result = session.run("""
                MATCH (e:Entity)-[r:RELATES_TO]-(n:Entity)
                WHERE e.name IN $names
                RETURN r, startNode(r).name AS src, endNode(r).name AS tgt
                """, Map.of("names", entityNames));
            List<Relation> resultList = result.list(this::toRelation);
            log.info("[kxj: Neo4j getNeighborRelations耗时{}ms, 输入{}个, 返回{}个]", System.currentTimeMillis() - start, entityNames.size(), resultList.size());
            return resultList;
        }
    }

    /**
     * 预过滤候选实体: 按关键词匹配 name/description，返回候选实体名
     */
    public Set<String> filterEntityCandidates(List<String> keywords, List<String> requiredTypes, int limit) {
        long start = System.currentTimeMillis();
        if (keywords == null || keywords.isEmpty()) return Collections.emptySet();
        try (Session session = driver.session()) {
            String regex = keywords.stream().map(k -> "(?i).*" + k + ".*").collect(Collectors.joining("|"));
            String cypher = requiredTypes != null && !requiredTypes.isEmpty()
                ? """
                    MATCH (e:Entity)
                    WHERE (e.name =~ $regex OR e.description =~ $regex)
                      AND e.type IN $types
                    RETURN e.name AS name LIMIT $limit
                    """
                : """
                    MATCH (e:Entity)
                    WHERE (e.name =~ $regex OR e.description =~ $regex)
                    RETURN e.name AS name LIMIT $limit
                    """;
            Map<String, Object> params = new HashMap<>(Map.of("regex", regex, "limit", limit));
            if (requiredTypes != null && !requiredTypes.isEmpty()) {
                params.put("types", requiredTypes);
            }
            Result result = session.run(cypher, params);
            Set<String> resultSet = new HashSet<>(result.list(r -> r.get("name").asString()));
            log.info("[kxj: Neo4j filterEntityCandidates耗时{}ms, 返回{}个]", System.currentTimeMillis() - start, resultSet.size());
            return resultSet;
        }
    }

    /**
     * 预过滤候选关系: 按关键词匹配 description/keywords，返回候选 source-target 对
     */
    public Set<String> filterRelationCandidates(List<String> keywords, int limit) {
        long start = System.currentTimeMillis();
        if (keywords == null || keywords.isEmpty()) return Collections.emptySet();
        try (Session session = driver.session()) {
            String regex = keywords.stream().map(k -> "(?i).*" + k + ".*").collect(Collectors.joining("|"));
            Result result = session.run("""
                MATCH (s:Entity)-[r:RELATES_TO]->(t:Entity)
                WHERE (r.description =~ $regex OR ANY(k IN r.keywords WHERE k =~ $regex))
                RETURN s.name + '|<>|' + t.name AS pair LIMIT $limit
                """, Map.of("regex", regex, "limit", limit));
            Set<String> resultSet = new HashSet<>(result.list(r -> r.get("pair").asString()));
            log.info("[kxj: Neo4j filterRelationCandidates耗时{}ms, 返回{}个]", System.currentTimeMillis() - start, resultSet.size());
            return resultSet;
        }
    }

    /**
     * 根据chunkId获取原文
     */
    public List<Chunk> getChunksByIds(List<String> chunkIds) {
        long start = System.currentTimeMillis();
        if (chunkIds == null || chunkIds.isEmpty()) return Collections.emptyList();
        try (Session session = driver.session()) {
            Result result = session.run("""
                MATCH (c:Chunk) WHERE c.id IN $ids RETURN c
                """, Map.of("ids", chunkIds));
            List<Chunk> resultList = result.list(r -> Chunk.builder()
                .id(r.get("c").asNode().get("id").asString())
                .content(r.get("c").asNode().get("content").asString())
                .build());
            log.info("[kxj: Neo4j getChunksByIds耗时{}ms, 查询{}个, 返回{}个]", System.currentTimeMillis() - start, chunkIds.size(), resultList.size());
            return resultList;
        }
    }

    private Entity toEntity(Node n) {
        return Entity.builder()
            .name(n.get("name").asString())
            .type(n.get("type").asString())
            .description(n.get("description").asString())
            .sourceChunkIds(n.get("sourceChunkIds").asList(Value::asString))
            .build();
    }

    private Relation toRelation(org.neo4j.driver.Record rec) {
        org.neo4j.driver.types.Relationship r = rec.get("r").asRelationship();
        return Relation.builder()
            .source(rec.get("src").asString())
            .target(rec.get("tgt").asString())
            .description(r.get("description").asString())
            .keywords(r.get("keywords").asList(Value::asString))
            .strength(r.get("strength").asInt())
            .sourceChunkIds(r.get("sourceChunkIds").asList(Value::asString))
            .build();
    }

    @Override
    public void close() {
        driver.close();
    }
}
