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
    }

    /**
     * 插入或更新实体 (去重: 同名合并description和sourceChunkIds)
     */
    public void upsertEntity(Entity entity) {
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
        }
    }

    /**
     * 插入或更新关系 (去重: 同source-target合并description和sourceChunkIds)
     */
    public void upsertRelation(Relation relation) {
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
        }
    }

    /**
     * 插入文本块
     */
    public void upsertChunk(Chunk chunk) {
        try (Session session = driver.session()) {
            session.executeWriteWithoutResult(tx -> tx.run("""
                MERGE (c:Chunk {id: $id})
                ON CREATE SET c.content = $content
                """,
                Map.of("id", chunk.getId(), "content", chunk.getContent())
            ));
        }
    }



    /**
     * 建立Chunk到Entity的关联
     */
    public void linkChunkToEntity(String chunkId, String entityName) {
        try (Session session = driver.session()) {
            session.executeWriteWithoutResult(tx -> tx.run("""
                MATCH (c:Chunk {id: $chunkId}), (e:Entity {name: $entityName})
                MERGE (c)-[:HAS_ENTITY]->(e)
                """,
                Map.of("chunkId", chunkId, "entityName", entityName)
            ));
        }
    }

    /**
     * 批量按名称查询实体
     */
    public List<Entity> getEntitiesByNames(List<String> names) {
        if (names == null || names.isEmpty()) return Collections.emptyList();
        try (Session session = driver.session()) {
            Result result = session.run("""
                MATCH (e:Entity) WHERE e.name IN $names RETURN e
                """, Map.of("names", names));
            return result.list(r -> toEntity(r.get("e").asNode()));
        }
    }

    /**
     * 批量按source-target查询关系
     */
    public List<Relation> getRelationsByPairs(List<String[]> pairs) {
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
        return all;
    }


    /**
     * 低阶检索: 按实体名关键词匹配实体 (兜底方案，向量检索失败时使用)
     */
    public List<Entity> queryEntitiesByKeywords(List<String> keywords, int topK) {
        if (keywords == null || keywords.isEmpty()) return Collections.emptyList();
        try (Session session = driver.session()) {
            String regex = keywords.stream().map(k -> "(?i).*" + k + ".*").collect(Collectors.joining("|"));
            Result result = session.run("""
                MATCH (e:Entity)
                WHERE e.name =~ $regex
                RETURN e LIMIT $limit
                """, Map.of("regex", regex, "limit", topK));
            return result.list(r -> toEntity(r.get("e").asNode()));
        }
    }

    /**
     * 高阶检索: 按关键词匹配关系 (兜底方案)
     */
    public List<Relation> queryRelationsByKeywords(List<String> keywords, int topK) {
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
            return all.stream()
                .collect(Collectors.toMap(
                    r -> r.getSource() + "->" + r.getTarget(),
                    r -> r,
                    (a, b) -> a.getStrength() >= b.getStrength() ? a : b
                ))
                .values().stream().limit(topK).collect(Collectors.toList());
        }
    }

    /**
     * 获取一跳邻居实体和关系
     */
    public List<Entity> getNeighborEntities(List<String> entityNames) {
        if (entityNames == null || entityNames.isEmpty()) return Collections.emptyList();
        try (Session session = driver.session()) {
            Result result = session.run("""
                MATCH (e:Entity)-[:RELATES_TO]-(n:Entity)
                WHERE e.name IN $names AND NOT n.name IN $names
                RETURN DISTINCT n
                """, Map.of("names", entityNames));
            return result.list(r -> toEntity(r.get("n").asNode()));
        }
    }

    public List<Relation> getNeighborRelations(List<String> entityNames) {
        if (entityNames == null || entityNames.isEmpty()) return Collections.emptyList();
        try (Session session = driver.session()) {
            Result result = session.run("""
                MATCH (e:Entity)-[r:RELATES_TO]-(n:Entity)
                WHERE e.name IN $names
                RETURN r, startNode(r).name AS src, endNode(r).name AS tgt
                """, Map.of("names", entityNames));
            return result.list(this::toRelation);
        }
    }

    /**
     * 根据chunkId获取原文
     */
    public List<Chunk> getChunksByIds(List<String> chunkIds) {
        if (chunkIds == null || chunkIds.isEmpty()) return Collections.emptyList();
        try (Session session = driver.session()) {
            Result result = session.run("""
                MATCH (c:Chunk) WHERE c.id IN $ids RETURN c
                """, Map.of("ids", chunkIds));
            return result.list(r -> Chunk.builder()
                .id(r.get("c").asNode().get("id").asString())
                .content(r.get("c").asNode().get("content").asString())
                .build());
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
