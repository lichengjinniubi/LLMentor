# 模块化 RAG（Spring AI RetrievalAugmentationAdvisor）

## 1. 本章目标

前面几章（混合检索、重排序、图检索）我们都是**自己手写拼接** RAG 流程代码：先检索、再融合、再拼提示词、最后调模型。这套方式灵活，但每加一个优化点（问题改写、查询扩展、文档合并）都要改主流程，扩展性差。

Spring AI 官方提供了一套**模块化 RAG** 的支持，核心组件是 `RetrievalAugmentationAdvisor`。它把 RAG 流程拆成多个可插拔的阶段，按固定顺序串联，开发者只需要按需组合各阶段的组件，不用再手写胶水代码。

本章目标：

- 理解 `RetrievalAugmentationAdvisor` 的五个阶段及各自职责；
- 在项目里落地一套可逐组件验证的模块化 RAG 演示；
- 明确它和现有「混合检索 + 图检索」手写链路的关系与定位差异。

> 课程原文对 Spring AI 模块化 RAG 的评价是「比较弱，聊胜于无」。它适合简单场景快速搭建，复杂定制（多路召回融合、图召回、自定义 rerank）仍然建议用本项目已有的手写链路。两者是互补关系，不是替换关系。

## 2. 整体流程

### 2.1 链路总览

`RetrievalAugmentationAdvisor` 是一个 `Advisor`，挂在 `ChatClient` 上后，会在模型生成**之前**拦截请求，按下面的顺序执行：

```text
用户提问
   │
   ▼
QueryTransformer（检索前：改写 / 压缩 / 翻译）        ← 可选
   │
   ▼
QueryExpander（检索前：一个问题扩展成多个）          ← 可选
   │
   ▼
DocumentRetriever（检索：从向量库取文本块）          ← 唯一必需
   │
   ▼
DocumentJoiner（检索后：多路结果合并 / 去重 / 排序）  ← 可选（用了扩展就推荐配）
   │
   ▼
QueryAugmenter（生成前：把检索结果拼进提示词）        ← 可选（有默认实现）
   │
   ▼
大模型生成回答
```

用法极其简洁，检索逻辑全被 advisor 拦截，业务侧只需要：

```java
String answer = chatClient.prompt()
        .advisors(retrievalAugmentationAdvisor)
        .user("用户的问题")
        .call()
        .content();
```

### 2.2 各阶段说明

| 阶段 | 接口 | 默认 / 常用实现 | 作用 |
|---|---|---|---|
| 检索前预处理 | `QueryTransformer` | `CompressionQueryTransformer` | 多轮对话压缩：把历史 + 当前问题总结成一个完整、独立、补全代词主语的新查询 |
| | | `RewriteQueryTransformer` | 关键词改写：去掉冗余口语化表达，改成更利于检索的问法（不感知上下文） |
| | | `TranslationQueryTransformer` | 语言翻译：把问题翻译成文档库的语言，避免中英文不一致导致检索不到 |
| 检索前扩展 | `QueryExpander` | `MultiQueryExpander` | 一个问题扩展成 N 个语义不同但相关的问题，提升召回率 |
| 检索 | `DocumentRetriever` | `VectorStoreDocumentRetriever` | **唯一必需**：从 VectorStore 做相似度检索，支持 topK、相似度阈值、元数据过滤 |
| 检索后合并 | `DocumentJoiner` | `ConcatenationDocumentJoiner` | 多查询结果按文档 ID 去重、按相似度分数降序排序 |
| 生成前增强 | `QueryAugmenter` | `ContextualQueryAugmenter` | 把检索到的文档内容按模板拼进提示词，交给模型生成 |

### 2.3 与现有混合检索链路的关系

项目里目前有两套 RAG 能力，定位不同：

| 维度 | 手写混合检索（`HybridRetrievalService`） | 模块化 RAG（`RetrievalAugmentationAdvisor`） |
|---|---|---|
| 召回路数 | 向量 + BM25 + 图，三路 RRF 融合 | 单路向量检索（`VectorStoreDocumentRetriever`） |
| 扩展性 | 高，任意组件可插入、可自定义融合策略 | 中，阶段固定，组件可插拔但融合逻辑内置 |
| 适合场景 | 复杂业务、需要多路召回 + rerank + 图召回 | 简单场景、快速搭建标准 RAG、学习官方组件用法 |
| 后处理 | 自研 RRF + `RerankService` | 内置 `DocumentJoiner`（去重排序），无 rerank |

所以模块化 RAG **不替换**现有链路，而是作为官方标准组件的学习与演示补充。生产环境的复杂检索仍走 `HybridRetrievalService`。

## 3. 代码结构

| 组件 | 位置 | 职责 |
|---|---|---|
| `ModularRagService` | `service/ModularRagService.java` | 构建各阶段组件组合，提供 7 个 chat 方法（basic / filter / compression / rewrite / translation / expansion / full） |
| `RagModularController` | `controller/RagModularController.java` | 暴露 `/rag/modular/*` 调试接口，每个组件一个端点 |
| `RetrievalAugmentationAdvisor` | Spring AI `spring-ai-rag` | 核心编排 Advisor，把五个阶段串联 |
| `VectorStoreDocumentRetriever` | Spring AI `spring-ai-rag` | 向量检索器，绑定项目的 PgVector `VectorStore` |

依赖声明在 `pom.xml`：

```xml
<!-- Spring AI Modular RAG -->
<dependency>
    <groupId>org.springframework.ai</groupId>
    <artifactId>spring-ai-rag</artifactId>
    <version>${spring-ai.version}</version>
</dependency>
```

> 说明：`spring-ai-rag` 1.1.0 原本是 `spring-ai-advisors-vector-store` 的传递依赖，已经在 classpath 上。这里显式声明是为了让「模块化 RAG 用到了这个库」在 pom 里一目了然，版本统一受 `${spring-ai.version}`（1.1.0）管理。各组件的真实包名与 builder 方法已通过 `javap` 反编译核对，与课程文档一致。

本模块没有新增 `application.yml` 配置项：向量检索的 topK / 阈值直接在 `ModularRagService` 里用默认值（topK=5、threshold=0.5）写死，元数据过滤通过接口参数运行时传入，无需启动配置。

## 4. 为什么这样写

### 4.1 为什么 DocumentRetriever 是唯一必需的阶段

没有检索就没有上下文，RAG 就退化成纯 LLM 对话。其余四个阶段都是「让检索更准 / 让结果更好用」的增强：

- `QueryTransformer` / `QueryExpander` 优化的是**检索输入**（问题）；
- `DocumentJoiner` 优化的是**检索输出**（结果合并）；
- `QueryAugmenter` 优化的是**生成输入**（提示词），且不配置时有默认实现兜底。

所以 `RetrievalAugmentationAdvisor.builder().documentRetriever(...).build()` 这一句就能跑通一个最简 RAG。

### 4.2 为什么用了 QueryExpander 就要配 DocumentJoiner

`MultiQueryExpander` 会把一个问题扩展成 3 个，每个问题独立检索一次。如果不去重合并：

- 同一篇文档会被多个扩展问题重复命中，重复喂给模型，浪费 token；
- 多篇文档的顺序不稳定，影响 rerank 前的候选质量。

`ConcatenationDocumentJoiner` 按文档 ID 去重、按相似度分数降序，正好解决这个问题。所以文档里的示例也是「扩展 + 合并」成对出现。

### 4.3 为什么元数据过滤要运行时传参，而不是构建时写死

`ModularRagService.chatWithFilter` 里：

```java
chatClient.prompt()
    .advisors(advisor)
    .advisors(a -> a.param(VectorStoreDocumentRetriever.FILTER_EXPRESSION,
            "fileName == '" + fileName + "'"))
    .user(query)
```

过滤表达式是在**调用时**通过 `a.param(...)` 动态注入的，而不是构建 advisor 时写死。好处是同一个 advisor 实例可以服务不同 `fileName` 的请求，不用每次重建。`VectorStoreDocumentRetriever.FILTER_EXPRESSION` 是一个公开的常量 key，advisor 内部会从请求参数里取它。

### 4.4 为什么 QueryTransformer 的三个实现都要传 chatClientBuilder

`CompressionQueryTransformer` / `RewriteQueryTransformer` / `TranslationQueryTransformer` 本质上都是**多调用一次大模型**——让 LLM 把原问题改写成更适合检索的问题。所以它们的 builder 都需要一个能调模型的 `ChatClient.Builder`：

```java
CompressionQueryTransformer.builder()
    .chatClientBuilder(ChatClient.builder(chatModel))  // 要能调模型
    .build()
```

三者的区别在于是否感知上下文：

- `Compression` 会读取历史消息，把「他的字是什么」补全成「刘备的字是什么」；
- `Rewrite` 不读历史，只做关键词精简，所以替换不了代词；
- `Translation` 不读历史，只做语言翻译。

### 4.5 为什么不直接用模块化 RAG 替换现有混合检索

课程原文也说了 Spring AI 的模块化 RAG「比较弱」。具体到本项目：

1. **只有单路向量召回**，无法接入 BM25 和图召回这两路，也无法做 RRF 融合；
2. **没有 rerank**，`DocumentJoiner` 只做去重排序，不像本项目的 `RerankService` 用 qwen-rerank 精排；
3. **实体链接等定制能力缺失**，比如图检索里的「问题包含电影名」定位种子节点，模块化 RAG 没有对应扩展点。

所以它适合「标准单路 RAG」的快速搭建和官方组件学习，复杂检索仍走手写链路。两者并存。

## 5. 涉及的代码文件

- 依赖声明：[pom.xml](../pom.xml)
- 模块化 RAG 服务：[ModularRagService.java](../src/main/java/com/ai/rag/service/ModularRagService.java)
- 调试接口：[RagModularController.java](../src/main/java/com/ai/rag/controller/RagModularController.java)
- 配置文件（无新增项，向量库配置复用已有）：[application.yml](../src/main/resources/application.yml)

## 6. 参考资料

- 课程文档：《✅Spring AI中的Modular RAG支持》
  - 核心结论：`RetrievalAugmentationAdvisor` 封装完整 RAG 流程，组件可插拔；除 `DocumentRetriever` 外其余可选
  - 示例：用《三国演义》第三回构建知识库，演示压缩 / 改写 / 翻译 / 扩展 / 合并 / 增强全流程
- Spring AI 官方：`org.springframework.ai.rag.*` 包（1.1.0）
  - `advisor.RetrievalAugmentationAdvisor`
  - `preretrieval.query.transformation.*`（Compression / Rewrite / Translation）
  - `preretrieval.query.expansion.MultiQueryExpander`
  - `retrieval.search.VectorStoreDocumentRetriever`
  - `retrieval.join.ConcatenationDocumentJoiner`
  - `generation.augmentation.ContextualQueryAugmenter`
- Spring AI ChatClient API：`prompt().advisors().messages().user().call().content()`

## 7. 怎么使用

### 7.1 启动应用

确保向量库里已有语料（参考混合检索章节的入库流程），然后：

```bash
cd /Users/momo/AILearn/LLMentor/LlMentor/service
export DASHSCOPE_API_KEY=<百炼 API Key>
JAVA_HOME=<JDK17+ 路径> ./mvnw -pl ai-framework/rag -am spring-boot:run
```

服务端口 `8083`。模块化 RAG 不需要额外配置，`ChatModel` 和 `VectorStore` 都由现有的自动装配注入。

### 7.2 接口一览

| 接口 | 组件组合 | 说明 |
|---|---|---|
| `GET /rag/modular/basic` | 仅 `DocumentRetriever` | 最简 RAG |
| `GET /rag/modular/filter` | `DocumentRetriever` + 运行时过滤 | 只在指定 fileName 文档里检索 |
| `GET /rag/modular/compression` | `CompressionQueryTransformer` + Retriever | 多轮压缩，需带历史 |
| `GET /rag/modular/rewrite` | `RewriteQueryTransformer` + Retriever | 关键词改写 |
| `GET /rag/modular/translation` | `TranslationQueryTransformer` + Retriever | 翻译后检索 |
| `GET /rag/modular/expansion` | `MultiQueryExpander` + Retriever + `DocumentJoiner` | 查询扩展 + 合并去重 |
| `GET /rag/modular/full` | Expander + Retriever + Joiner + `QueryAugmenter` | 全流程 |

### 7.3 调用示例

```bash
# 1. 最简 RAG
curl -G "http://localhost:8083/rag/modular/basic" \
  --data-urlencode "query=刘备和张飞什么关系"

# 2. 带元数据过滤（只在指定文档里找）
curl -G "http://localhost:8083/rag/modular/filter" \
  --data-urlencode "query=xxx" \
  --data-urlencode "fileName=三国演义.txt"

# 3. 多轮压缩（不传历史用内置《三国演义》演示历史）
curl -G "http://localhost:8083/rag/modular/compression" \
  --data-urlencode "query=他的字是什么"
# 也可以自己传历史：
#   &prevUser=刘备是谁的后人&prevAssistant=中山靖王刘胜之后

# 4. 关键词改写
curl -G "http://localhost:8083/rag/modular/rewrite" \
  --data-urlencode "query=我正在看三国演义，我很喜欢他，你告诉我他的字到底是什么？"

# 5. 翻译检索（英文问题 → 翻译成中文再检索）
curl -G "http://localhost:8083/rag/modular/translation" \
  --data-urlencode "query=What is Liu Bei's courtesy name?" \
  --data-urlencode "targetLanguage=zh"

# 6. 查询扩展
curl -G "http://localhost:8083/rag/modular/expansion" \
  --data-urlencode "query=刘备和张飞什么关系"

# 7. 全流程
curl -G "http://localhost:8083/rag/modular/full" \
  --data-urlencode "query=刘备和张飞什么关系"
```

## 8. 验证方式

### 8.1 编译验证

```bash
cd /Users/momo/AILearn/LLMentor/LlMentor/service
JAVA_HOME=<JDK17+ 路径> ./mvnw -pl ai-framework/rag compile -DskipTests
```

> 注意：本机默认 `JAVA_HOME` 是 JDK 8，而项目目标是 Java 17，必须显式指定 JDK 17+，否则 surefire / 编译会因 class 版本不兼容报错。

### 8.2 端到端验证

启动后按 7.3 的 curl 逐个调用，预期：

- `/basic`：返回基于向量检索的回答；
- `/compression`：观察日志里压缩前后的 query，代词应被替换为明确主语（如「他的字是什么」→「刘备的字是什么」）；
- `/rewrite`：改写后的问题应去掉冗余表达，但因无上下文，代词不会被替换；
- `/translation`：英文问题被翻译成中文后再检索；
- `/expansion`：检索日志应显示多路查询（原始 + 3 条扩展），结果经过去重；
- `/full`：走完整流水线，`ContextualQueryAugmenter` 生成的提示词应包含检索到的文档内容。

可通过打断点或日志观察 `RetrievalAugmentationAdvisor` 内部各阶段的输入输出，对照第 2 节的流程图理解执行顺序。

### 8.3 与课程文档对照

课程文档用《三国演义》第三回构建知识库做演示。本项目若向量库中已入库《三国演义》相关语料，可直接用相同问题复现文档中的效果；若语料不同，接口逻辑仍然成立，只是回答内容随语料变化。

## 9. 已知限制与后续优化

1. **单路召回**：当前只用了 `VectorStoreDocumentRetriever`，无法接入 BM25 / 图召回。Spring AI 1.1.0 的模块化 RAG 没有提供多路融合的扩展点，复杂召回仍需走手写 `HybridRetrievalService`。
2. **无 rerank**：`DocumentJoiner` 只做去重 + 分数排序，没有精排。若需要 rerank，得在 `QueryAugmenter` 之前插入自定义 `DocumentPostProcessor`（`RetrievalAugmentationAdvisor` 的 builder 支持 `documentPostProcessors`），可作为后续优化点。
3. **topK / 阈值硬编码**：目前写在 `ModularRagService` 里，后续可抽到 `application.yml` 的 `rag.modular.*` 配置项，和 `rag.graph.*` 保持一致的风格。
4. **无单元测试**：当前只做了编译验证，未补 `ModularRagServiceTest`。由于各组件内部都要调大模型，单测需 mock `ChatClient` / `VectorStore`，可参照 `GraphRagServiceTest` 的 mock 方式补充。
5. **过滤表达式字符串拼接**：`chatWithFilter` 里 `fileName` 直接拼进表达式字符串，若 fileName 含特殊字符可能有注入风险。生产环境应改用 `FilterExpressionBuilder` 构造结构化表达式，而不是字符串拼接。
