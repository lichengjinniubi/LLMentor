# 01 · 混合检索（向量 + BM25 + RRF）

## 1. 本章目标

解决单一检索方式的固有缺陷：

- **向量检索**语义理解强，但遇到型号、缩写、编号、专有名词（如 `PANZHENG`）时容易召回不准；
- **BM25 关键词检索**精确匹配强，但不懂同义词和模糊表达（「重置密码」vs「找回密码」）。

混合检索把两者并行召回，再用 **RRF（Reciprocal Rank Fusion）** 按名次融合，既保住语义召回，又补上关键词精确性。

设计约束是「轻量」：不引入 Elasticsearch 等额外中间件，全部能力跑在现有 Spring Boot 单进程内。

## 2. 整体流程

### 2.1 链路总览

```text
                        ┌──────────────────────────────┐
                        │  应用启动                    │
                        │  SELECT id, content          │
                        │  FROM vector_st              │
                        │  → Lucene 内存索引（BM25）   │
                        └──────────────────────────────┘

入库：
文档 → 读取 → 清洗 → 分片(300 token) → EmbeddingService.embedAndStore
                                              ├─ vectorStore.add(batch)        → PgVector
                                              └─ bm25IndexService.addDocuments → Lucene

检索：
query ─┬─ 向量召回（PgVector, topK=20, threshold=0）
       └─ 关键词召回（Lucene BM25, topK=20）
                    ↓
              RRF 融合（k=60）
                    ↓
              topK（默认 5）→ Prompt → ChatModel
```

### 2.2 启动阶段

`LuceneBm25IndexService` 是单例 Bean，构造时执行 `rebuildFromDatabase()`：

1. 读取配置 `spring.ai.vectorstore.pgvector.table-name`（默认 `vector_st`）；
2. 执行 `select id::text as id, content from vector_st`；
3. 用 `SmartChineseAnalyzer` 分词后写入 Lucene `ByteBuffersDirectory`；
4. 建立 `DirectoryReader` 供检索使用。

这样做的好处是：Lucene 索引不是另一份"业务数据源"，而是 PgVector 的派生索引，重启后自动与向量库对齐。

### 2.3 入库阶段

所有入库入口（`/rag/embed`、`/rag/embedding/embed`、`/rag/embedding/embedWithMetaData`）最终都会调用 `EmbeddingService.embedAndStore`，它是唯一写入口：

```java
for (int i = 0; i < documents.size(); i += EMBED_BATCH_SIZE) {
    List<Document> batch = documents.subList(i, Math.min(i + EMBED_BATCH_SIZE, documents.size()));
    vectorStore.add(batch);
    try {
        bm25IndexService.addDocuments(batch);
    } catch (Exception e) {
        log.warn("同步 BM25 索引失败，批次起始下标：{}", i, e);
    }
}
```

要点：

- 批次大小 9 是为了适配 DashScope text-embedding-v4 的单次批量限制；
- 写 Lucene 用 `writer.updateDocument(new Term("id", id), doc)`，同一 id 重复入库不会产生重复文档；
- Lucene 写入失败只记 warn，不回滚向量入库，避免因为关键词索引问题导致主链路不可用（之后可调用 `/rag/hybrid/rebuild` 修复）。

### 2.4 检索阶段

`HybridRetrievalService.search(query, topK)` 依次做三件事：

1. **向量召回**：`SearchRequest.builder().query(q).topK(20).similarityThreshold(0.0)`；
2. **关键词召回**：`QueryParser` + `SmartChineseAnalyzer`，默认 OR 语义，取 20 条；
3. **RRF 融合**：两路结果按 id 去重，`score = Σ 1 / (60 + rank)`，取 topK。

任意一路抛异常（例如 Embedding API 超时、额度不足）时，该方法会降级为空列表，另一路仍可正常返回结果。

### 2.5 生成阶段

`/rag/hybrid/chat` 在召回结果之上复用固定 Prompt 模板：

```text
请基于以下提供的参考文档内容，回答用户的问题。
如果参考文档中没有相关信息，请直接说明"没有找到相关信息"，不要编造内容。

参考文档:
{documents}

用户问题: {question}
```

融合后的文档按 `=========文档分隔线===========` 拼接后填入 `{documents}`。

## 3. 代码结构

| 组件 | 位置 | 职责 |
|---|---|---|
| `LuceneBm25IndexService` | `service/LuceneBm25IndexService.java` | 内存索引的建库、增量写入、重建、BM25 检索 |
| `RrfFusion` | `service/RrfFusion.java` | 纯函数式 RRF 融合，按 id 去重并记录命中来源 |
| `HybridRetrievalService` | `service/HybridRetrievalService.java` | 编排两路召回 + 融合，处理降级 |
| `RagHybridController` | `controller/RagHybridController.java` | 对外 HTTP 接口：查询、问答、重建、统计 |
| `EmbeddingService` | `service/EmbeddingService.java` | 向量入库的唯一入口，同时同步关键词索引 |

关键参数集中在两个类里：

| 参数 | 值 | 位置 | 说明 |
|---|---|---|---|
| `EMBED_BATCH_SIZE` | 9 | `EmbeddingService` | DashScope 批量限制 |
| `RECALL_TOP_K` | 20 | `HybridRetrievalService` | 每路召回条数 |
| `RRF_K` | 60 | `HybridRetrievalService` | RRF 平滑常数 |
| `defaultValue = "5"` | 5 | `RagHybridController` | 默认返回条数 |

## 4. 为什么这样写

### 4.1 为什么用 Lucene，而不是 Elasticsearch

文档里的做法是「PgVector + ES 双写」，效果最好，但需要额外维护一个 ES 实例、索引 mapping、分词器插件和健康检查。

当前项目是学习与演示场景，数据量在万级以内，Lucene 直接以内存目录运行即可：

- 零额外进程，随 Spring Boot 一起启动；
- 自带 BM25 打分与中文分词器（SmartChineseAnalyzer）；
- 数据可从 PgVector 派生，不需要第二套持久化。

当数据量到百万级、需要高亮/多字段/集群时，再把 `LuceneBm25IndexService` 替换为 ES 实现即可，上层 `HybridRetrievalService` 不需要改。

### 4.2 为什么用 RRF，而不是加权求和

向量相似度是 0~1 的 cosine 分，BM25 是无上界的相关性分，两者量纲不同：

- 加权求和必须先做归一化（min-max / z-score），而归一化参数会随语料变化，还需要调 α；
- RRF 只使用「名次」，天然免疫分数量纲问题，且没有需要训练的参数。

因此默认 `score(d) = Σ 1 / (60 + rank)`，`k=60` 是论文中的经验值，两路各 20 条时表现稳定。

### 4.3 为什么向量召回把阈值设为 0、topK 设为 20

原 `EmbeddingService.similaritySearch(query)` 默认 `topK=5`、`similarityThreshold=0.5`。放到混合检索里会有两个问题：

- 阈值 0.5 会过滤掉大量语义相关但分数略低的片段，向量路可能只剩 1~2 条，融合时几乎不起作用；
- topK=5 的候选池太小，RRF 没有足够的名次可以做交叉。

所以混合检索单独构造 `SearchRequest`，把阈值降到 0、召回扩到 20。`EmbeddingService` 原有的默认方法保持不变，不影响其他章节的实验。

### 4.4 为什么启动全量重建 + 入库增量 + 手动重建

三种同步方式各自解决一个场景：

- **启动全量重建**：保证服务重启后索引与向量库一致，不依赖上次进程的残余状态；
- **入库增量**：保证新文档立即可被关键词检索到；
- **`POST /rag/hybrid/rebuild`**：当直接操作数据库、或增量写入失败时，提供一个人工兜底。

三者都以 PgVector 为唯一事实来源，避免出现"两套数据各自维护"的不一致。

### 4.5 为什么强调 id 对齐

RRF 是按 id 去重的：同一条 chunk 如果向量路和关键词路返回的 id 不一致，融合结果里就会出现两条重复内容，分数也无法叠加。

Lucene 写入时直接使用 Spring AI `Document.getId()`，与 PgVector 中存储的 id 完全一致，因此两路可以正确合并；这一点在 `LuceneBm25IndexService.addDocuments` 与 `rebuildFromDatabase` 中都做了统一。

### 4.6 为什么用 SmartChineseAnalyzer

- 中文没有空格，标准分词器无法正确切词；
- SmartCN 是 Lucene 官方提供的中文分词器，无需额外下载词典，部署成本最低；
- 对英文标识符（`PANZHENG`、`Netty`）会保留原词并统一小写，索引与查询两侧一致，精确匹配仍然有效。

查询侧使用 `QueryParser.escape(queryText)` 转义 `+ - && || ( ) { } [ ] ^ " ~ * ? : \ /` 等特殊字符，防止用户输入把查询语法打乱。

### 4.7 为什么先不上重排序

Cross-Encoder / bge-reranker 能进一步提升排序质量，但会引入模型下载、推理耗时和额外的服务依赖。当前先用 RRF 把"召回覆盖"做对，等有了评测集（recall@5、MRR）再决定是否值得加重排。

## 5. 涉及的代码文件

- 依赖声明：[pom.xml](../pom.xml)
- 索引与检索：[LuceneBm25IndexService.java](../src/main/java/com/ai/rag/service/LuceneBm25IndexService.java)
- RRF 融合：[RrfFusion.java](../src/main/java/com/ai/rag/service/RrfFusion.java)
- 编排与降级：[HybridRetrievalService.java](../src/main/java/com/ai/rag/service/HybridRetrievalService.java)
- HTTP 接口：[RagHybridController.java](../src/main/java/com/ai/rag/controller/RagHybridController.java)
- 入库同步：[EmbeddingService.java](../src/main/java/com/ai/rag/service/EmbeddingService.java)
- 原有向量检索：[RagRetrieverController.java](../src/main/java/com/ai/rag/controller/RagRetrieverController.java)
- 单元测试：
  - [RrfFusionTest.java](../src/test/java/com/ai/rag/service/RrfFusionTest.java)
  - [LuceneBm25IndexServiceTest.java](../src/test/java/com/ai/rag/service/LuceneBm25IndexServiceTest.java)
- 配置文件：[application.yml](../src/main/resources/application.yml)

## 6. 参考资料

- 课程文档：《✅RAG优化技术：混合检索》（云效 Thoughts / LLMentor 知识库）
  - 子文档：《✅使用ElasticSearch做关键词检索》
  - 核心结论：并行多路召回 + 结果融合；融合方式为加权求和或 RRF / Cross-Encoder
- LangChain `EnsembleRetriever`：包装多个 Retriever，默认使用 RRF 合并
- LlamaIndex `QueryFusionRetriever`：`mode="reciprocal_rerank"` 即 RRF 模式
- RRF 原始论文：Cormack, Clarke, Buettcher. *Reciprocal Rank Fusion outperforms Condorcet and individual Rank Learning Methods*. SIGIR 2009
- Lucene 8.6.2：`BM25Similarity`、`SmartChineseAnalyzer`、`QueryParser`
- Spring AI 1.1：`VectorStore`、`SearchRequest`、`Document`

## 7. 怎么使用

### 7.1 启动

```bash
cd /Users/momo/AILearn/LLMentor/LlMentor/service
JAVA_HOME=<JDK17+ 路径> ./mvnw -pl ai-framework/rag -am spring-boot:run
```

> 注意：本机系统 `mvn` 为 3.6.2，低于编译插件要求的 3.6.3，请使用 `./mvnw`。

启动日志中应出现：

```text
BM25 索引重建完成，共 29 条
Started RagApplication in 4.098 seconds
```

### 7.2 接口一览

| 方法 | 路径 | 参数 | 说明 |
|---|---|---|---|
| GET | `/rag/hybrid/query` | `query`、`topK`(默认 5) | 只做混合召回，返回两路数量与融合结果 |
| GET | `/rag/hybrid/chat` | `query`、`topK`(默认 5) | 混合召回 + 大模型回答 |
| POST | `/rag/hybrid/rebuild` | 无 | 从 `vector_st` 全量重建关键词索引 |
| GET | `/rag/hybrid/stats` | 无 | 返回当前 BM25 索引文档数 |

### 7.3 调用示例

```bash
# 召回结果（含每路命中数量、每条命中的来源）
curl -G "http://localhost:8083/rag/hybrid/query" \
  --data-urlencode "query=盘整行情" \
  --data-urlencode "topK=3"

# 问答
curl -G "http://localhost:8083/rag/hybrid/chat" \
  --data-urlencode "query=PANZHENG 函数是做什么的？" \
  --data-urlencode "topK=3"

# 新增文档后重建索引
curl -X POST "http://localhost:8083/rag/hybrid/rebuild"
```

`/query` 返回结构：

```json
{
  "query": "盘整行情",
  "vectorCount": 20,
  "bm25Count": 13,
  "documents": [
    {
      "id": "b1acd097-...",
      "content": "1、减少盘整行情中的交易次数-PANZHENG ...",
      "score": 0.03278688524590164,
      "sources": ["vector", "bm25"]
    }
  ]
}
```

- `sources` 包含 `vector` 和 `bm25` 表示两路都命中（分数为两者之和）；
- 只包含一个来源表示仅单路命中。

### 7.4 新增文档后如何使用

1. 调用任意入库接口，例如：

   ```bash
   curl -G "http://localhost:8083/rag/embedding/embed" \
     --data-urlencode "filePath=/path/to/your.pdf"
   ```

2. 入库会自动增量写入 BM25 索引，无需额外操作；
3. 如果绕过了应用直接写 PG，或怀疑索引不一致，调用 `POST /rag/hybrid/rebuild`；
4. 用 `/rag/hybrid/stats` 确认文档数是否符合预期。

## 8. 验证方式

### 8.1 单元测试

```bash
JAVA_HOME=<JDK17+ 路径> ./mvnw -pl ai-framework/rag -am test
```

覆盖内容：

- `RrfFusionTest`：融合排序正确、跨路同 id 去重与分数累加；
- `LuceneBm25IndexServiceTest`：中文检索、英文标识符检索、无命中返回空、同 id 更新不重复。

6 个用例全部通过。

### 8.2 端到端验证记录

基于本地 `vector_st` 中 29 条真实 chunk：

| 请求 | 向量召回 | BM25 召回 | 结论 |
|---|---|---|---|
| `query=盘整行情` | 20 | 13 | Top3 均为两路同时命中，首位是最相关段落 |
| `query=PANZHENG` | 20 | 7 | 精确标识符命中正常 |
| `chat=PANZHENG 函数是做什么的？` | — | — | 回答"返回 1 表示盘整，0 表示不是盘整"，内容来自检索文档 |
| `POST /rebuild` | — | — | 重建成功，文档数 29 |

## 9. 已知限制与后续优化

**当前限制**

- 索引在内存中，重启需要重建；数据量特别大时启动会变慢；
- 只对 `content` 单字段建索引，`fileName` 等元数据只做存储，不参与过滤；
- 多实例部署时各实例索引独立，若数据频繁变更需要改成外部共享索引（ES/OpenSearch）；
- 没有高亮、没有自定义停用词表、没有同义词扩展；
- 未接入重排序模型。

**后续可选优化**

1. 增加 `recall@5` / `MRR` 评测脚本，用数据驱动 `topK` 与 `k` 的取值；
2. 引入 `bge-reranker` 或 Cross-Encoder，对 RRF 后的 top 20 重排，再取 top 5；
3. 把 `SmartChineseAnalyzer` 换成 IK 分词器，提升领域词汇切分质量；
4. 支持按 `fileName` 等元数据做混合过滤（Lucene `BooleanQuery` + PgVector filter 表达式）；
5. 若切换 ES，只需替换 `LuceneBm25IndexService`，保持 `search(query, topK)` 返回结构不变。
