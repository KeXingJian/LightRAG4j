#!/usr/bin/env node
/**
 * 合成语料生成器 — 为 LightRAG4j 基准测试生成可控语料
 *
 * 用法:
 *   node scripts/gen-corpus.mjs --size medium --lang zh --out benchmark/dataset/tech-zh --seed 42
 *
 * 参数:
 *   --size   small|medium|large   语料规模(默认 medium)
 *   --lang   zh|en                语料语言(默认 zh)
 *   --out    输出目录              (默认 benchmark/dataset/<lang>-<size>-<seed>)
 *   --seed   随机种子              (默认 42,保证可复现)
 *
 * 产物:
 *   raw/corpus.txt        语料原文(纯文本,FileParser 直接支持)
 *   queries.json          查询集 + ground truth
 *   manifest.json         元信息
 */
import fs from 'node:fs';
import path from 'node:path';
import { createHash } from 'node:crypto';

// ---------- 参数解析 ----------
const args = process.argv.slice(2);
const get = (k, d) => {
  const i = args.indexOf(k);
  return i >= 0 && args[i + 1] ? args[i + 1] : d;
};
const SIZE = get('--size', 'medium');
const LANG = get('--lang', 'zh');
const SEED = Number(get('--seed', '42'));

// 规模定义: [目标token, 目标实体数, 目标关系数]
const SIZES = {
  small:  { tokens: 5000,  entities: 40,  relations: 50 },
  medium: { tokens: 50000, entities: 200, relations: 260 },
  large:  { tokens: 500000,entities: 600, relations: 800 },
};
const CONF = SIZES[SIZE];
if (!CONF) throw new Error(`未知 --size: ${SIZE}`);

const OUT_DIR = get('--out', `benchmark/dataset/${LANG}-${SIZE}-${SEED}`);
const RAW_DIR = path.join(OUT_DIR, 'raw');

// ---------- 可复现随机 ----------
function mulberry32(seed) {
  return function () {
    seed |= 0; seed = (seed + 0x6D2B79F5) | 0;
    let t = Math.imul(seed ^ (seed >>> 15), 1 | seed);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}
const rand = mulberry32(SEED);
const pick = (arr) => arr[Math.floor(rand() * arr.length)];
const chance = (p) => rand() < p;

// ---------- 命名池 ----------
const NAMES = LANG === 'zh' ? {
  person: ['张伟', '李娜', '王强', '刘洋', '陈静', '杨帆', '赵磊', '黄敏', '周杰', '吴芳'],
  org: ['星海科技', '云帆集团', '蓝鲸实验室', '天枢研究院', '锐进股份', '晨曦软件'],
  loc: ['北京', '上海', '深圳', '杭州', '成都', '武汉', '西安', '南京'],
  concept: ['分布式系统', '图神经网络', '语义分块', '向量检索', '知识图谱', '强化学习'],
} : {
  person: ['Alice', 'Bob', 'Carol', 'David', 'Eve', 'Frank', 'Grace', 'Henry'],
  org: ['StarTech', 'CloudSail', 'BlueWhale Lab', 'SkyHub', 'RapidCo', 'DawnSoft'],
  loc: ['Beijing', 'Shanghai', 'Shenzhen', 'Hangzhou', 'Chengdu', 'Wuhan'],
  concept: ['Distributed Systems', 'Graph Neural Networks', 'Semantic Chunking', 'Vector Retrieval', 'Knowledge Graphs', 'Reinforcement Learning'],
};

// 实体类型池
const ENT_TYPES = ['Person', 'Organization', 'Location', 'Concept'];

// 关系模板(按语言)
const REL_T = LANG === 'zh' ? [
  (a, b) => `${a} 与 ${b} 建立了合作关系，共同推进项目落地。`,
  (a, b) => `${a} 是 ${b} 的核心成员，负责关键技术研发。`,
  (a, b) => `${a} 位于 ${b}，拥有完整的研发与制造体系。`,
  (a, b) => `${a} 深度应用了 ${b}，显著提升了系统性能。`,
  (a, b) => `${a} 的成果发表于 ${b}，获得业内广泛关注。`,
  (a, b) => `${a} 投资了 ${b}，双方在多个领域展开合作。`,
  (a, b) => `${a} 隶属于 ${b}，共享统一的研发平台。`,
  (a, b) => `${a} 参与推动了 ${b} 的标准化工作。`,
] : [
  (a, b) => `${a} established a partnership with ${b} to advance the project.`,
  (a, b) => `${a} is a core member of ${b}, responsible for key R&D.`,
  (a, b) => `${a} is located in ${b}, with complete R&D and manufacturing.`,
  (a, b) => `${a} deeply applies ${b}, significantly improving performance.`,
  (a, b) => `${a}'s work was published at ${b}, gaining wide attention.`,
  (a, b) => `${a} invested in ${b}, collaborating across multiple fields.`,
  (a, b) => `${a} belongs to ${b}, sharing a unified R&D platform.`,
  (a, b) => `${a} helped drive the standardization of ${b}.`,
];

// 无实体过渡句(稀释密度用)
const FILLER = LANG === 'zh' ? [
  '这些技术在过去数年中得到了快速发展。',
  '相关团队为此投入了大量资源。',
  '这一进展对整个行业产生了深远影响。',
  '研究者们正在探索更高效的解决方案。',
  '市场对此表现出了浓厚兴趣。',
] : [
  'These technologies have developed rapidly over the past few years.',
  'Related teams have invested significant resources.',
  'This progress has had a profound impact on the industry.',
  'Researchers are exploring more efficient solutions.',
  'The market has shown strong interest in this.',
];

// ---------- 生成实体 ----------
function genEntities(count) {
  const entities = [];
  const used = new Set();
  let poolIdx = 0;
  const pool = [...NAMES.person, ...NAMES.org, ...NAMES.loc, ...NAMES.concept];
  while (entities.length < count) {
    // 优先用命名池,池耗尽后拼接派生名
    let name;
    if (poolIdx < pool.length && used.size < pool.length) {
      name = pool[poolIdx++];
    } else {
      name = `${pick(NAMES.concept)}#${entities.length}`;
    }
    if (used.has(name)) continue;
    used.add(name);
    const type = ENT_TYPES[Math.floor(rand() * ENT_TYPES.length)];
    entities.push({ name, type });
  }
  return entities;
}

// ---------- 生成关系(保证无自环、按类型语义搭配合法) ----------
function genRelations(entities, count) {
  const relations = [];
  const seen = new Set();
  const typeValid = (a, b) => {
    // 简化: 任意类型可连(真实语料也不会完全严格)
    return a !== b;
  };
  while (relations.length < count) {
    const a = pick(entities);
    const b = pick(entities);
    const key = [a.name, b.name].sort().join('||');
    if (!typeValid(a, b) || seen.has(key)) continue;
    seen.add(key);
    relations.push({ source: a, target: b, text: pick(REL_T)(a.name, b.name) });
  }
  return relations;
}

// ---------- 组装段落 ----------
function genCorpus(entities, relations, targetTokens) {
  const paras = [];
  const estTokens = (s) => (LANG === 'zh' ? s.length : s.split(/\s+/).length);
  let total = 0;
  let ri = 0;

  // 每个实体至少出现一次
  for (const e of entities) {
    const sent = LANG === 'zh' ? `${e.name} 是本次基准语料中定义的核心${e.type}之一。` : `${e.name} is one of the core ${e.type}s defined in this benchmark corpus.`;
    paras.push([sent]);
    total += estTokens(sent);
  }
  // 打散成段落(每段 3~6 句)
  const shuffled = [...relations];
  for (let i = shuffled.length - 1; i > 0; i--) {
    const j = Math.floor(rand() * (i + 1));
    [shuffled[i], shuffled[j]] = [shuffled[j], shuffled[i]];
  }
  const queue = [...shuffled];

  while (total < targetTokens && queue.length > 0) {
    const para = [];
    const n = 3 + Math.floor(rand() * 4); // 3~6 句
    for (let k = 0; k < n && queue.length > 0; k++) {
      const rel = queue.shift();
      para.push(rel.text);
      // 25% 概率追加一条过渡句稀释密度
      if (chance(0.25)) para.push(pick(FILLER));
    }
    const text = para.join('');
    paras.push(para);
    total += estTokens(text);
  }
  return { paras, total };
}

// ---------- 生成查询集 ----------
function genQueries(entities, relations) {
  const queries = [];
  let id = 0;
  const factQ = LANG === 'zh'
    ? (e) => `请介绍 ${e.name}。`
    : (e) => `Please introduce ${e.name}.`;
  const relQ = LANG === 'zh'
    ? (r) => `${r.source} 与 ${r.target} 之间是什么关系?`
    : (r) => `What is the relationship between ${r.source} and ${r.target}?`;

  // 事实型: 抽前 N 个实体
  for (const e of entities.slice(0, Math.min(15, entities.length))) {
    queries.push({
      id: `Q${++id}`, type: 'fact', mode: 'hybrid',
      query: factQ(e),
      expectedEntities: [e.name],
      expectedPassage: null,
    });
  }
  // 关系型: 抽前 N 个关系
  for (const r of relations.slice(0, Math.min(15, relations.length))) {
    queries.push({
      id: `Q${++id}`, type: 'relation', mode: 'hybrid',
      query: relQ(r),
      expectedEntities: [r.source, r.target],
      expectedPassage: null,
    });
  }
  // 综述型: 用概念类实体
  const concepts = entities.filter((e) => e.type === 'Concept').slice(0, Math.min(8, entities.length));
  for (const c of concepts) {
    queries.push({
      id: `Q${++id}`, type: 'summary', mode: 'hybrid',
      query: LANG === 'zh' ? `综合语料内容,总结 ${c.name} 相关的信息。` : `Summarize the information about ${c.name} from the corpus.`,
      expectedEntities: [c.name],
      expectedPassage: null,
    });
  }
  return queries;
}

// ---------- 主流程 ----------
const entities = genEntities(CONF.entities);
const relations = genRelations(entities, CONF.relations);
const { paras, total } = genCorpus(entities, relations, CONF.tokens);
const queries = genQueries(entities, relations);

const corpusText = paras.map((p) => p.join('\n')).join('\n\n');
const sha = createHash('sha256').update(corpusText).digest('hex').slice(0, 12);

fs.mkdirSync(RAW_DIR, { recursive: true });
fs.writeFileSync(path.join(RAW_DIR, 'corpus.txt'), corpusText, 'utf8');
fs.writeFileSync(path.join(OUT_DIR, 'queries.json'), JSON.stringify(queries, null, 2), 'utf8');
fs.writeFileSync(path.join(OUT_DIR, 'manifest.json'), JSON.stringify({
  name: `${LANG}-${SIZE}-${SEED}`,
  lang: LANG, size: SIZE, seed: SEED,
  entities: entities.length, relations: relations.length,
  passages: paras.length,
  estimatedTokens: total,
  corpusSha256: sha,
  files: ['raw/corpus.txt'],
}, null, 2), 'utf8');

console.log(`[kxj: 语料生成完成]`);
console.log(`  目录: ${OUT_DIR}`);
console.log(`  语言: ${LANG} | 规模: ${SIZE} | seed: ${SEED}`);
console.log(`  实体: ${entities.length} | 关系: ${relations.length} | 段落: ${paras.length}`);
console.log(`  估算token: ${total} | sha256: ${sha}`);
