# 模块化 RAG（LangChain4j DefaultRetrievalAugmentor）

## 1. 本章目标（先说人话）

上一章我们用 **Spring AI** 的 `RetrievalAugmentationAdvisor` 搭了一套模块化 RAG。其实 **LangChain4j** 也有一套同样思路的东西，而且功能更全。它的核心叫 `DefaultRetrievalAugmentor`——你可以把它理解成一个「RAG 流水线组装器」：把「改写问题 → 选检索器 → 检索 → 合并结果 → 拼提示词」这几步拆成可拆卸的零件，想用哪个装哪个。

本章做三件事：

1. 用大白话讲清楚 `DefaultRetrievalAugmentor` 的 5 个零件分别是干嘛的；
2. 在 `langchain4j` 模块里把这些零件都跑通，每个零件一个接口，方便你逐个观察效果；
3. 对比一下它和 Spring AI 那套的区别——为什么说 LangChain4j 在 RAG 这块「更强一点」。

> 课程原文的结论：LangChain4j 的 RAG 组件比 Spring AI 更丰富，尤其多了 **内容聚合（重排序）** 和 **查询路由** 这两层，Spring AI 没有内置。

## 2. 整体流程

### 2.1 流水线总览

`DefaultRetrievalAugmentor` 把一次问答拆成 5 步，按顺序执行：

```text
用户提问
   │
   ▼
① QueryTransformer   检索前「改问题」：压缩/富化、扩展成多个问题        ← 可选
   │
   ▼
② QueryRouter        检索前「选检索器」：把问题发给哪个/哪些检索器       ← 可选
   │
   ▼
③ ContentRetriever   「去捞内容」：向量库 or 互联网                      ← 必需（可被 Router 间接提供）
   │
   ▼
④ ContentAggregator  检索后「合并结果」：多路结果去重 + RRF/重排序        ← 可选（Spring AI 没有这层！）
   │
   ▼
⑤ ContentInjector    生成前「拼提示词」：把捞到的内容塞进提问里           ← 可选（有默认实现）
   │
   ▼
大模型生成回答
```

用法极简——检索的全过程被 `RetrievalAugmentor` 拦截了，业务代码只剩一行：

```java
String answer = AiServices.builder(Assistant.class)
        .chatModel(chatModel)
        .retrievalAugmentor(augmentor)   // 装好流水线
        .build()
        .chat("用户的问题");
```

### 2.2 五个零件分别是什么

| 零件 | 接口 | 常用实现 | 大白话解释 |
|---|---|---|---|
| ① 改问题 | `QueryTransformer` | `CompressingQueryTransformer` | **富化**：结合聊天历史，把「他的字是什么」补全成「刘备的字是什么」 |
| | | `ExpandingQueryTransformer` | **扩展**：把一个问题拆成 3 个相关问题，多角度检索提高召回 |
| ② 选检索器 | `QueryRouter` | 自定义 lambda | 写规则：含「今天/最新」走 Web，否则走向量库 |
| | | `LanguageModelQueryRouter` | 让大模型判断该用哪个检索器（多数据源时好用） |
| | | `DefaultQueryRouter` | 不写路由时的默认：把问题发给所有配置好的检索器 |
| ③ 捞内容 | `ContentRetriever` | `EmbeddingStoreContentRetriever` | 从向量库做相似度检索（最常用） |
| | | `WebSearchContentRetriever` | 实时搜互联网（需要 Tavily/Google 等搜索引擎） |
| ④ 合并结果 | `ContentAggregator` | `DefaultContentAggregator` | 用 **RRF**（倒数排名融合）合并多路结果并去重 |
| | | `ReRankingContentAggregator` | 用 Cross-Encoder 模型（如 Jina）精排，需额外依赖 |
| ⑤ 拼提示词 | `ContentInjector` | `DefaultContentInjector` | 把检索到的文档和用户问题拼成最终提示词 |

> ⚠️ 一个坑：`contentRetriever` 和 `queryRouter` 二选一配就行。因为你传 `contentRetriever` 时，框架内部其实就是帮你 `new DefaultQueryRouter(retriever)` 包了一层。两个都配会互相覆盖。

### 2.3 和 Spring AI 模块化 RAG 的区别

| 维度 | Spring AI `RetrievalAugmentationAdvisor` | LangChain4j `DefaultRetrievalAugmentor` |
|---|---|---|
| 改问题 | 有（Compression / Rewrite / Translation） | 有（Compressing / Expanding） |
| 选检索器 | 无独立 Router 概念 | **有 `QueryRouter`**，支持规则路由 + LLM 智能路由 |
| 合并/重排 | 无内置聚合层 | **有 `ContentAggregator`**（RRF + 可选模型重排） |
| 拼提示词 | `QueryAugmenter` | `ContentInjector`（可自定义模板） |
| Web 实时搜索 | 需自己写 | 内置 `WebSearchContentRetriever` + Tavily/Google |

一句话：**LangChain4j 把「多路召回怎么融合」这一步也标准化了，Spring AI 没做。** 所以课程说它「能力更强、实现更丰富」。

## 3. 代码结构

| 组件 | 位置 | 职责 |
|---|---|---|
| `RagConfig` | `config/RagConfig.java` | 装配向量模型（百炼兼容模式）+ 向量库（默认内存） |
| `ModularRagService` | `service/ModularRagService.java` | 6 条流水线，覆盖文档全部组件，带详细注释 |
| `ModularRagController` | `controller/ModularRagController.java` | 暴露 `/rag/*` 调试接口 |
| `application.yml` | `resources/application.yml` | 新增 `langchain4j.rag.embedding` 与 `tavily.api-key` 配置 |

依赖方面：核心 RAG 类（`DefaultRetrievalAugmentor` 等）都在 `langchain4j-core` 里，模块已传递依赖，**无需新增依赖**就能跑。只有切换到 PgVector 或 Jina 重排时才需要加依赖（见第 9 节）。

本模块没有新增启动配置项的强依赖：向量模型和向量库都在 `RagConfig` 里用默认值装配好了，直接启动即可。

## 4. 为什么这样写

### 4.1 为什么向量库默认用 InMemoryEmbeddingStore

课程原文明确说「EmbeddingStore 默认只有 InMemoryEmbeddingStore」。用内存实现的好处：

- 零外部依赖，启动即用，最适合跟着课程一步步观察每个组件的效果；
- 不污染远程 PgVector 里已有的 Spring AI 数据（用的是独立表，本就隔离，但内存更省心）。

代价是重启就清空，需要重新调 `/rag/ingest`。要持久化换 PgVector，见第 9 节。

### 4.2 为什么向量模型走百炼 OpenAI 兼容模式，而不是单独配

模块现有的 `chatModel` 就是通过 `langchain4j.open-ai.*` 指向百炼兼容端点（`https://dashscope.aliyuncs.com/compatible-mode/v1`）。百炼的同一个 API Key 既能调对话模型也能调 embedding 模型，所以 `RagConfig` 直接复用 yml 里已有的 `langchain4j.open-ai.chat-model.api-key`，不引入第二套密钥配置。

> 注意：`langchain4j-open-ai-spring-boot-starter` 默认只自动装配 chat-model，不会自动装 embedding-model（因为 yml 没有 embedding-model 配置段），所以向量模型需要在 `RagConfig` 里手动声明 Bean。

### 4.3 为什么 QueryTransformer 要自己包一层组合

`DefaultRetrievalAugmentor.builder()` 的 `queryTransformer(...)` 只接受**一个** `QueryTransformer`。想同时用「压缩 + 扩展」，就得自己写个 lambda 把它们串起来：先压缩（通常产出 1 个补全后的问题），再对它逐个扩展。`QueryTransformer` 是函数式接口（`Collection<Query> transform(Query)`），组合起来很自然。

### 4.4 为什么 Web 搜索做成「没 Key 就降级」

Tavily 是可选的。如果用户没配 `TAVILY_API_KEY`，不应该让整个应用启动失败或接口报错。所以 `webRetrieverOrNull()` 在 Key 为空时返回 null，路由/聚合逻辑里判断到 null 就只用向量检索器——接口照样能跑，只是少了实时搜索这一路。

### 4.5 为什么用 6 条流水线而不是 1 个大而全的

课程文档是逐个组件讲的。为了让你能**单独观察每个零件的效果**，我把它拆成 6 个接口：从「只有检索」到「全流程」逐步叠加。比如想看清 `CompressingQueryTransformer` 有没有把「他」补全成「刘备」，就调 `/rag/transform`，对比 `/rag/basic` 的差异。全堆在一个接口里反而看不出每个组件的作用。

## 5. 涉及的代码文件

- 基础设施装配：[RagConfig.java](../src/main/java/com/ai/langchain4j/config/RagConfig.java)
- 6 条流水线（核心，注释最详细）：[ModularRagService.java](../src/main/java/com/ai/langchain4j/service/ModularRagService.java)
- 调试接口：[ModularRagController.java](../src/main/java/com/ai/langchain4j/controller/ModularRagController.java)
- 对话记忆（已有，复用）：[ChatMemoryConfig.java](../src/main/java/com/ai/langchain4j/config/ChatMemoryConfig.java)
- 配置文件：[application.yml](../src/main/resources/application.yml)
- 依赖声明（无新增，核心在传递依赖里）：[pom.xml](../pom.xml)

## 6. 参考资料

- 课程文档：《✅LangChain4J中的Modular RAG支持》
  - 核心结论：`DefaultRetrievalAugmentor` 等价于 Spring AI 的 Advisor，但多了 QueryRouter 和 ContentAggregator 两层
  - 示例：向量检索、Web 搜索（Tavily）、混合检索路由、LLM 智能路由、RRF 重排
- LangChain4j 官方（1.8.0，本模块所用版本）：
  - `dev.langchain4j.rag.DefaultRetrievalAugmentor`
  - `dev.langchain4j.rag.query.transformer.{Compressing,Expanding}QueryTransformer`
  - `dev.langchain4j.rag.query.router.{Default,LanguageModel}QueryRouter`
  - `dev.langchain4j.rag.content.retriever.{EmbeddingStore,WebSearch}ContentRetriever`
  - `dev.langchain4j.rag.content.aggregator.{Default,ReRanking}ContentAggregator`
  - `dev.langchain4j.rag.content.injector.DefaultContentInjector`
- 嵌入存储扩展：https://github.com/langchain4j/langchain4j/tree/main/docs/docs/integrations/embedding-stores
- 重排模型扩展：https://github.com/langchain4j/langchain4j/tree/main/docs/docs/integrations/scoring-reranking-models

## 7. 怎么使用

### 7.1 启动应用

langchain4j 模块端口是 **8022**。向量模型复用百炼 Key（已在 yml 配好），所以不配环境变量也能跑基础功能；要用 Web 搜索再额外配 Tavily Key：

```bash
cd /Users/momo/AILearn/LLMentor/LlMentor/service
export TAVILY_API_KEY=<你的 Tavily Key>     # 可选，不配则 Web 搜索自动降级
JAVA_HOME=<JDK17+ 路径> ./mvnw -pl ai-framework/langchain4j -am spring-boot:run
```

> ⚠️ 本机默认 `JAVA_HOME` 是 JDK 8，而项目目标是 Java 17，必须显式指定 JDK 17+，否则编译/启动会因 class 版本不兼容报错。

### 7.2 接口一览

| 接口 | 对应流水线 | 覆盖的组件 |
|---|---|---|
| `POST /rag/ingest` | 入库 | EmbeddingModel + EmbeddingStore |
| `GET /rag/basic` | 最简 | 仅 ③ EmbeddingStoreContentRetriever |
| `GET /rag/transform` | 改问题 | ① Compressing + Expanding |
| `GET /rag/router-hybrid` | 规则路由 | ② 自定义 QueryRouter（向量/Web） |
| `GET /rag/router-llm` | 智能路由 | ② LanguageModelQueryRouter |
| `GET /rag/aggregator` | 结果融合 | ② DefaultQueryRouter + ④ RRF |
| `GET /rag/full` | 全流程 | ①+②+④+⑤ 全部 |

### 7.3 调用示例

```bash
# 0. 先入库（RAG 的前提：库里得先有料）
curl -X POST "http://localhost:8022/rag/ingest" \
  -H "Content-Type: application/json" \
  -d '["刘备字玄德，是蜀汉的开国皇帝。","张飞字翼德，是刘备的结义兄弟。","关羽字云长，与刘备张飞桃园三结义。"]'

# 1. 最简 RAG：纯向量检索
curl -G "http://localhost:8022/rag/basic" --data-urlencode "query=刘备的字是什么"

# 2. 改问题：先富化（结合历史）再扩展成 3 个问题检索
curl -G "http://localhost:8022/rag/transform" --data-urlencode "query=他的字是什么"

# 3. 规则路由：含「今天」走 Web 搜索，否则走向量库
curl -G "http://localhost:8022/rag/router-hybrid" --data-urlencode "query=今天北京天气怎么样"
curl -G "http://localhost:8022/rag/router-hybrid" --data-urlencode "query=刘备的字是什么"

# 4. LLM 智能路由：让大模型自己选检索器
curl -G "http://localhost:8022/rag/router-llm" --data-urlencode "query=今天有什么科技新闻"

# 5. 多路召回 + RRF 融合（向量库和 Web 都查，再合并去重）
curl -G "http://localhost:8022/rag/aggregator" --data-urlencode "query=刘备"

# 6. 全流程：改写 → 智能路由 → 融合 → 自定义提示词
curl -G "http://localhost:8022/rag/full" --data-urlencode "query=刘备的字是什么"
```

## 8. 验证方式

### 8.1 编译验证

```bash
cd /Users/momo/AILearn/LLMentor/LlMentor/service
JAVA_HOME=<JDK17+ 路径> ./mvnw -pl ai-framework/langchain4j -am compile -DskipTests
```

已用 JDK 21 验证通过（EXIT=0），`RagConfig` / `ModularRagService` / `ModularRagController` 三个 class 正常生成。

### 8.2 端到端验证

启动后按 7.3 的顺序调用：

1. 先 `/rag/ingest` 入库，返回「已入库 N 条文本片段」；
2. `/rag/basic` 应能基于入库内容回答（如「刘备的字是什么」→「玄德」）；
3. 对比 `/rag/transform`：观察日志中 `CompressingQueryTransformer` 输出的改写后问题，确认代词被补全；
4. `/rag/router-hybrid` 配了 Tavily 时，含「今天」的问题应返回实时搜索结果，否则返回向量库结果；
5. `/rag/aggregator` 配了 Tavily 时，应能看到向量 + Web 两路结果被 RRF 合并。

可在 `ModularRagService` 各方法里打断点，观察 `DefaultRetrievalAugmentor` 内部 5 个阶段的输入输出，对照第 2 节的流程图理解执行顺序。

## 9. 已知限制与后续优化

1. **向量库用内存，重启丢失**：当前是 `InMemoryEmbeddingStore`，每次启动要重新 `/rag/ingest`。切换到持久化的 PgVector：
   - 加依赖（版本与模块保持 1.8.0-beta15 系列）：
     ```xml
     <dependency>
         <groupId>dev.langchain4j</groupId>
         <artifactId>langchain4j-pgvector</artifactId>
         <version>1.8.0-beta15</version>
     </dependency>
     ```
   - 在 `RagConfig` 把 `embeddingStore()` 换成 `PgVectorEmbeddingStore.builder().host(...).port(...).database(...).user(...).password(...).table("lc4j_embeddings").dimension(1024).build()`，连接信息从环境变量注入（项目已有的远程 PgVector：`118.26.36.174:5433`，库 `rag_test`，建议用独立表名避免和 Spring AI 数据混在一起）。

2. **重排只用了 RRF，没用模型精排**：`DefaultContentAggregator` 是 RRF，没有用 Cross-Encoder 模型精排。要升级成 `ReRankingContentAggregator`（如 Jina）：加 `langchain4j-jina` 依赖，注入 `JinaScoringModel` 作为 `ScoringModel`。当前为了不引入额外依赖和 API Key，演示用 RRF 就够观察「聚合层」的作用了。

3. **`LanguageModelQueryRouter` 的版本差异**：课程文档示例用的是 `.retriever("VECTOR", vectorRetriever)`，但本模块用的 **langchain4j 1.8.0** 里 API 是 `.retrieverToDescription(Map<ContentRetriever, String>)`。代码已按 1.8.0 的真实签名写（写代码前用 javap 核对过），如果将来升级 langchain4j 版本，这里可能要跟着改。

4. **无单元测试**：当前只做了编译验证。各组件内部都要调大模型，单测需要 mock `ChatModel` / `EmbeddingModel`，可参照 rag 模块已有的 mock 方式后续补充。

5. **提示：现有 yml 里 chat-model 的 API Key 是明文写死的**。本次新增的 embedding 配置和 tavily Key 都走了环境变量占位符，但旧的 chat-model key 仍是硬编码——按项目「敏感配置不硬编码」的约定，建议后续统一迁移到环境变量（本次未改动，避免影响现有功能）。
