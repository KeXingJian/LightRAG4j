package com.github.lightrag.benchmark;

import com.github.lightrag.model.Chunk;
import com.github.lightrag.model.Entity;
import com.github.lightrag.model.Relation;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

/**
 * 中文合成语料生成器(基准专用) - 对应 scripts/gen-corpus.mjs
 * 生成可控的实体/关系/段落/查询集,保证可复现(固定 seed)
 */
public final class BenchData {

    private static final String[] PERSON = {"张伟", "李娜", "王强", "刘洋", "陈静", "杨帆", "赵磊", "黄敏"};
    private static final String[] ORG = {"星海科技", "云帆集团", "蓝鲸实验室", "天枢研究院", "锐进股份"};
    private static final String[] LOC = {"北京", "上海", "深圳", "杭州", "成都"};
    private static final String[] CONCEPT = {"分布式系统", "图神经网络", "语义分块", "向量检索", "知识图谱", "强化学习"};

    private static final String[] REL_T = {
            "{a} 与 {b} 建立了合作关系，共同推进项目落地。",
            "{a} 是 {b} 的核心成员，负责关键技术研发。",
            "{a} 位于 {b}，拥有完整的研发与制造体系。",
            "{a} 深度应用了 {b}，显著提升了系统性能。",
            "{a} 投资了 {b}，双方在多个领域展开合作。",
    };

    private BenchData() {
    }

    public record Corpus(List<Entity> entities, List<Relation> relations, List<Chunk> chunks, List<Query> queries) {
    }

    public record Query(String id, String query, List<String> expectedEntities, String mode) {
    }

    public static Corpus generate(int entityCount, int relationCount, int chunkCount, long seed) {
        Random rand = new Random(seed);
        Set<String> used = new LinkedHashSet<>();

        List<Entity> entities = new ArrayList<>();
        // 优先用命名池,不足时派生
        String[] pool = concat(PERSON, ORG, LOC, CONCEPT);
        for (int i = 0; i < entityCount; i++) {
            String name;
            if (i < pool.length) {
                name = pool[i];
            } else {
                name = CONCEPT[i % CONCEPT.length] + "#" + (i / CONCEPT.length);
            }
            if (!used.add(name)) {
                name = CONCEPT[rand.nextInt(CONCEPT.length)] + "#" + i;
                used.add(name);
            }
            String type = i < PERSON.length ? "Person"
                    : i < PERSON.length + ORG.length ? "Organization"
                    : i < PERSON.length + ORG.length + LOC.length ? "Location" : "Concept";
            entities.add(Entity.builder()
                    .name(name)
                    .type(type)
                    .description(type + ":" + name + " 是基准语料中的核心概念。")
                    .sourceChunkIds(new ArrayList<>())
                    .build());
        }

        // 生成关系(无自环、不重复)
        Set<String> relKeys = new LinkedHashSet<>();
        List<Relation> relations = new ArrayList<>();
        while (relations.size() < relationCount) {
            Entity a = entities.get(rand.nextInt(entities.size()));
            Entity b = entities.get(rand.nextInt(entities.size()));
            if (a.getName().equals(b.getName())) continue;
            String key = a.getName().compareTo(b.getName()) <= 0
                    ? a.getName() + "||" + b.getName() : b.getName() + "||" + a.getName();
            if (!relKeys.add(key)) continue;
            String tpl = REL_T[rand.nextInt(REL_T.length)];
            relations.add(Relation.builder()
                    .source(a.getName())
                    .target(b.getName())
                    .description(tpl.replace("{a}", a.getName()).replace("{b}", b.getName()))
                    .keywords(List.of(a.getName(), b.getName()))
                    .strength(1)
                    .sourceChunkIds(new ArrayList<>())
                    .build());
        }

        // 生成段落(实体/关系密集的中文文本)
        List<Chunk> chunks = new ArrayList<>();
        for (int i = 0; i < chunkCount; i++) {
            StringBuilder sb = new StringBuilder();
            int sentences = 3 + rand.nextInt(4);
            for (int s = 0; s < sentences; s++) {
                if (!relations.isEmpty() && rand.nextBoolean()) {
                    Relation r = relations.get(rand.nextInt(relations.size()));
                    sb.append(r.getDescription()).append("。");
                } else {
                    Entity e = entities.get(rand.nextInt(entities.size()));
                    sb.append(e.getName()).append(" 是").append(e.getType()).append("类型的核心实体。");
                }
            }
            String content = sb.toString();
            chunks.add(Chunk.builder()
                    .id(UUID.randomUUID().toString())
                    .content(content)
                    .build());
        }

        // 生成查询集(事实/关系/综述三型)
        List<Query> queries = new ArrayList<>();
        for (int i = 0; i < Math.min(15, entities.size()); i++) {
            Entity e = entities.get(i);
            queries.add(new Query("Q" + (queries.size() + 1),
                    "请介绍 " + e.getName() + "。", List.of(e.getName()), "hybrid"));
        }
        for (int i = 0; i < Math.min(15, relations.size()); i++) {
            Relation r = relations.get(i);
            queries.add(new Query("Q" + (queries.size() + 1),
                    r.getSource() + " 与 " + r.getTarget() + " 之间是什么关系?",
                    List.of(r.getSource(), r.getTarget()), "hybrid"));
        }

        return new Corpus(entities, relations, chunks, queries);
    }

    /**
     * 全链路使用的最小规模(冒烟/CI)
     */
    public static Corpus small() {
        return generate(40, 50, 10, 42L);
    }

    /**
     * 标准基线规模
     */
    public static Corpus medium() {
        return generate(200, 260, 60, 42L);
    }

    private static String[] concat(String[]... arrays) {
        int len = 0;
        for (String[] a : arrays) len += a.length;
        String[] out = new String[len];
        int idx = 0;
        for (String[] a : arrays) {
            System.arraycopy(a, 0, out, idx, a.length);
            idx += a.length;
        }
        return out;
    }
}
