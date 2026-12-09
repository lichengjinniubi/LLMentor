package com.ai.langchain4j.service;

import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.memory.chat.ChatMemoryProvider;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.input.PromptTemplate;
import dev.langchain4j.rag.DefaultRetrievalAugmentor;
import dev.langchain4j.rag.RetrievalAugmentor;
import dev.langchain4j.rag.content.aggregator.DefaultContentAggregator;
import dev.langchain4j.rag.content.injector.DefaultContentInjector;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.rag.content.retriever.EmbeddingStoreContentRetriever;
import dev.langchain4j.rag.content.retriever.WebSearchContentRetriever;
import dev.langchain4j.rag.query.Query;
import dev.langchain4j.rag.query.router.DefaultQueryRouter;
import dev.langchain4j.rag.query.router.LanguageModelQueryRouter;
import dev.langchain4j.rag.query.router.QueryRouter;
import dev.langchain4j.rag.query.transformer.CompressingQueryTransformer;
import dev.langchain4j.rag.query.transformer.ExpandingQueryTransformer;
import dev.langchain4j.rag.query.transformer.QueryTransformer;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.web.search.tavily.TavilyWebSearchEngine;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * LangChain4j 模块化 RAG 演示服务。
 *
 * <p>对应课程文档《LangChain4J中的Modular RAG支持》。核心编排器是
 * {@link DefaultRetrievalAugmentor}，它等价于 Spring AI 里的 RetrievalAugmentationAdvisor，
 * 把 RAG 拆成 5 个可插拔阶段，按固定顺序执行：
 *
 * <pre>
 *   用户问题
 *     │
 *     ▼
 *   ① QueryTransformer  检索前：改写 / 压缩 / 扩展问题（可选）
 *     │
 *     ▼
 *   ② QueryRouter       检索前：把问题路由给合适的检索器（可选）
 *     │
 *     ▼
 *   ③ ContentRetriever  检索：从向量库 / Web 取内容（必需，但可被 Router 间接提供）
 *     │
 *     ▼
 *   ④ ContentAggregator 检索后：多路结果融合 / 重排序（可选，Spring AI 没有这一层）
 *     │
 *     ▼
 *   ⑤ ContentInjector   生成前：把检索到的内容拼进提示词（可选，有默认实现）
 *     │
 *     ▼
 *   大模型生成回答
 * </pre>
 *
 * <p>本类提供 6 条流水线，覆盖文档里出现的全部组件：
 * <ul>
 *   <li>{@link #chatBasic}          —— 最简：仅 ③ 向量检索</li>
 *   <li>{@link #chatWithTransform}  —— ① 压缩 + 扩展 组合</li>
 *   <li>{@link #chatWithHybridRouter} —— ② 自定义规则路由（向量 vs Web）</li>
 *   <li>{@link #chatWithLlmRouter}  —— ② 大模型智能路由</li>
 *   <li>{@link #chatWithAggregator} —— ② 多路召回 + ④ RRF 融合</li>
 *   <li>{@link #chatFull}           —— ①+②+④+⑤ 全流程</li>
 * </ul>
 */
@Service
public class ModularRagService {

    /** 大语言模型（百炼 qwen-plus），由 langchain4j-open-ai-spring-boot-starter 自动装配。 */
    private final ChatModel chatModel;
    /** 向量模型，把文本转向量。在 {@link com.ai.langchain4j.config.RagConfig} 里手动声明。 */
    private final EmbeddingModel embeddingModel;
    /** 向量库（默认内存实现）。检索器从这里取文本。 */
    private final EmbeddingStore<TextSegment> embeddingStore;
    /** 对话记忆提供者，@MemoryId 需要它；用现成的内存版即可。 */
    private final ChatMemoryProvider chatMemoryProvider;
    /** Tavily API Key，用于 Web 搜索检索器；为空时 Web 检索自动降级为纯向量检索。 */
    private final String tavilyApiKey;

    public ModularRagService(ChatModel chatModel,
                             EmbeddingModel embeddingModel,
                             EmbeddingStore<TextSegment> embeddingStore,
                             ChatMemoryProvider chatMemoryProvider,
                             @Value("${tavily.api-key:${TAVILY_API_KEY:}}") String tavilyApiKey) {
        this.chatModel = chatModel;
        this.embeddingModel = embeddingModel;
        this.embeddingStore = embeddingStore;
        this.chatMemoryProvider = chatMemoryProvider;
        this.tavilyApiKey = tavilyApiKey;
    }

    /**
     * AiServices 的对话接口：声明一个接口即可，langchain4j 会在运行时动态生成实现类。
     * retrievalAugmentor 会在调用 chatModel 之前自动完成「检索 → 增强提示词」的全过程，
     * 业务侧只需要像调普通方法一样调用 chat()。
     */
    interface Assistant {
        String chat(String userMessage);
    }

    /**
     * 用指定的 RetrievalAugmentor 构建一个 Assistant 代理。
     * chatMemoryProvider 让每次对话可以带上下文（压缩式 QueryTransformer 会用到历史）。
     */
    private Assistant assistantWith(RetrievalAugmentor augmentor) {
        return AiServices.builder(Assistant.class)
                .chatModel(chatModel)
                .chatMemoryProvider(chatMemoryProvider)
                .retrievalAugmentor(augmentor)
                .build();
    }

    // ===================== ③ ContentRetriever：检索器 =====================

    /**
     * 向量检索器 EmbeddingStoreContentRetriever —— langchain4j 里最常用的检索器，
     * 等价于 Spring AI 的 VectorStoreDocumentRetriever。
     * 必需参数是 embeddingStore + embeddingModel；maxResults/minScore 控制 TopK 和相似度阈值。
     */
    private ContentRetriever vectorRetriever() {
        return EmbeddingStoreContentRetriever.builder()
                .embeddingStore(embeddingStore)
                .embeddingModel(embeddingModel)
                .maxResults(5)       // Top-K：最多返回 5 条
                .minScore(0.5)       // 相似度阈值：低于 0.5 的结果被过滤
                .build();
    }

    /**
     * Web 搜索检索器 WebSearchContentRetriever —— 不从向量库取，而是实时搜互联网，
     * 适合「今天」「最新」这类需要时效信息的问题。需要 Tavily Key，没有就返回 null。
     */
    private ContentRetriever webRetrieverOrNull() {
        if (!StringUtils.hasText(tavilyApiKey)) {
            return null;
        }
        return WebSearchContentRetriever.builder()
                .webSearchEngine(TavilyWebSearchEngine.builder()
                        .apiKey(tavilyApiKey)
                        .includeAnswer(true)       // 让 Tavily 直接抽取一个摘要答案
                        .searchDepth("advanced")   // 高级搜索模式，结果更全但更慢
                        .build())
                .maxResults(3)
                .build();
    }

    // ===================== 入库 =====================

    /**
     * 把一批文本向量化后存入向量库。RAG 的前提是「库里先有料」。
     * 流程：文本 → TextSegment → 调 embeddingModel 转向量 → 存入 embeddingStore。
     *
     * @return 成功入库的片段数量
     */
    public int ingest(List<String> texts) {
        List<TextSegment> segments = texts.stream()
                .map(TextSegment::from)
                .toList();
        // embedAll 一次性把多个片段转向量，返回 Response，.content() 拿到 List<Embedding>
        List<Embedding> embeddings = embeddingModel.embedAll(segments).content();
        // 同时存「向量」和「对应的原始文本」，检索时才能把命中的文本返回给模型
        embeddingStore.addAll(embeddings, segments);
        return embeddings.size();
    }

    // ===================== 流水线 1：最简 RAG =====================

    /**
     * 最简 RAG：只配一个向量检索器。
     * DefaultRetrievalAugmentor 在只给 contentRetriever 时，内部会用默认的 DefaultQueryRouter
     * 把它包一下，其余阶段（Transformer / Aggregator / Injector）都走默认实现或缺省。
     */
    public String chatBasic(String query) {
        RetrievalAugmentor augmentor = DefaultRetrievalAugmentor.builder()
                .contentRetriever(vectorRetriever())
                .build();
        return assistantWith(augmentor).chat(query);
    }

    // ===================== 流水线 2：问题改写（① QueryTransformer） =====================

    /**
     * 检索前先改写问题：
     * <ul>
     *   <li><b>CompressingQueryTransformer</b>——「富化」：结合对话历史，把指代不明的问题补全。
     *       比如历史聊过「刘备」，用户问「他的字是什么」，会被改写成「刘备的字是什么」。</li>
     *   <li><b>ExpandingQueryTransformer</b>——「扩展」：把一个问题拆成多个语义相关的问题，
     *       从不同角度检索，提高召回率。</li>
     * </ul>
     * DefaultRetrievalAugmentor 只接受一个 QueryTransformer，所以这里用一个组合 lambda
     * 把两者串起来：先压缩，再对压缩结果里的每个问题做扩展。
     */
    public String chatWithTransform(String query) {
        CompressingQueryTransformer compressing = CompressingQueryTransformer.builder()
                .chatModel(chatModel)   // 改写本质上是再调一次大模型，所以需要 chatModel
                .build();
        ExpandingQueryTransformer expanding = ExpandingQueryTransformer.builder()
                .chatModel(chatModel)
                .n(3)                    // 扩展成 3 个相关问题
                .build();

        // 组合：先压缩（通常产出 1 个问题），再逐个扩展
        QueryTransformer composed = q -> {
            Collection<Query> compressed = compressing.transform(q);
            List<Query> result = new ArrayList<>();
            for (Query one : compressed) {
                result.addAll(expanding.transform(one));
            }
            return result;
        };

        RetrievalAugmentor augmentor = DefaultRetrievalAugmentor.builder()
                .queryTransformer(composed)
                .contentRetriever(vectorRetriever())
                .build();
        return assistantWith(augmentor).chat(query);
    }

    // ===================== 流水线 3：规则路由（② QueryRouter，混合检索） =====================

    /**
     * 自定义查询路由：根据问题关键词决定走向量库还是走 Web 搜索。
     * QueryRouter 是函数式接口：入参 Query，出参 Collection<ContentRetriever>。
     * 这就是课程里「混合检索：向量数据库 + Web 搜索」的实现方式。
     *
     * <p>注意：contentRetriever 和 queryRouter 二选一配置即可——它们最终都在设置「用哪些检索器」，
     * 同时配会互相覆盖（源码里 contentRetriever 其实就是被包成了一个 DefaultQueryRouter）。
     */
    public String chatWithHybridRouter(String query) {
        ContentRetriever web = webRetrieverOrNull();
        ContentRetriever vector = vectorRetriever();

        QueryRouter router = q -> {
            String text = q.text();
            // 命中时效关键词 → 走 Web 实时搜索；否则走本地向量库
            boolean needRealtime = text.contains("最新") || text.contains("今天")
                    || text.contains("现在") || text.contains("当前");
            if (needRealtime && web != null) {
                return List.of(web);
            }
            return List.of(vector);
        };

        RetrievalAugmentor augmentor = DefaultRetrievalAugmentor.builder()
                .queryRouter(router)
                .build();
        return assistantWith(augmentor).chat(query);
    }

    // ===================== 流水线 4：大模型智能路由（② LanguageModelQueryRouter） =====================

    /**
     * 用大模型来判断该用哪个检索器，而不是写死关键词规则。
     * LanguageModelQueryRouter 接收「检索器 → 描述」的 Map，让 LLM 根据问题意图选。
     * 适合多数据源并存（向量库 / 图库 / 关系库 / Web）的场景。
     */
    public String chatWithLlmRouter(String query) {
        Map<ContentRetriever, String> retrieverToDescription = new LinkedHashMap<>();
        retrieverToDescription.put(vectorRetriever(),
                "本地知识库的向量检索，适合回答语料库里已经有的内容");
        ContentRetriever web = webRetrieverOrNull();
        if (web != null) {
            retrieverToDescription.put(web,
                    "互联网实时搜索，适合查询最新、今天、当前的实时信息");
        }

        LanguageModelQueryRouter router = LanguageModelQueryRouter.builder()
                .chatModel(chatModel)
                .retrieverToDescription(retrieverToDescription)
                .build();

        RetrievalAugmentor augmentor = DefaultRetrievalAugmentor.builder()
                .queryRouter(router)
                .build();
        return assistantWith(augmentor).chat(query);
    }

    // ===================== 流水线 5：结果融合（④ ContentAggregator，RRF） =====================

    /**
     * 多路召回 + 结果融合。让向量库和 Web 搜索「都查一遍」，再用 ContentAggregator 合并去重。
     * <ul>
     *   <li>DefaultQueryRouter(varargs)：把多个检索器打包，每个问题都发给所有检索器；</li>
     *   <li>DefaultContentAggregator：用 <b>RRF（倒数排名融合）</b>合并多路结果——
     *       这是 langchain4j 比 Spring AI 多出来的一层（Spring AI 没有内置聚合/重排）。</li>
     * </ul>
     * 如果没有 Tavily Key，就只剩向量一路，聚合器退化为单路透传，不影响运行。
     */
    public String chatWithAggregator(String query) {
        List<ContentRetriever> retrievers = new ArrayList<>();
        retrievers.add(vectorRetriever());
        ContentRetriever web = webRetrieverOrNull();
        if (web != null) {
            retrievers.add(web);
        }

        RetrievalAugmentor augmentor = DefaultRetrievalAugmentor.builder()
                .queryRouter(new DefaultQueryRouter(retrievers))  // 多路召回
                .contentAggregator(new DefaultContentAggregator())  // RRF 融合（这层 Spring AI 没有）
                .build();
        return assistantWith(augmentor).chat(query);
    }

    // ===================== 流水线 6：全流程 =====================

    /**
     * 把五个阶段全用上：问题改写 → 智能路由 → 多路检索 → RRF 融合 → 自定义提示词注入。
     * ContentInjector 负责「把检索到的文档和用户问题拼成最终提示词」。
     * 默认实现 DefaultContentInjector 只是简单拼接，这里自定义模板强调「只用资料回答」。
     * 模板占位符必须是 {{contents}}（检索到的内容）和 {{userMessage}}（用户原始问题）。
     */
    public String chatFull(String query) {
        // ① 改写：压缩 + 扩展
        QueryTransformer composed = composeTransformers();

        // ② 路由：LLM 智能选
        LanguageModelQueryRouter router = buildLlmRouter();

        // ⑤ 注入：自定义提示词模板
        DefaultContentInjector injector = DefaultContentInjector.builder()
                .promptTemplate(PromptTemplate.from("""
                        请仅根据下面提供的参考资料回答用户问题，参考资料里没有的信息就回答「根据现有资料无法回答」，不要编造。

                        参考资料：
                        {{contents}}

                        用户问题：{{userMessage}}
                        """))
                .build();

        RetrievalAugmentor augmentor = DefaultRetrievalAugmentor.builder()
                .queryTransformer(composed)
                .queryRouter(router)
                .contentAggregator(new DefaultContentAggregator())  // ④ RRF 融合
                .contentInjector(injector)
                .build();
        return assistantWith(augmentor).chat(query);
    }

    // ---- 全流程复用的小组件，抽出来避免重复 ----

    private QueryTransformer composeTransformers() {
        CompressingQueryTransformer compressing = CompressingQueryTransformer.builder()
                .chatModel(chatModel).build();
        ExpandingQueryTransformer expanding = ExpandingQueryTransformer.builder()
                .chatModel(chatModel).n(3).build();
        return q -> {
            List<Query> result = new ArrayList<>();
            for (Query one : compressing.transform(q)) {
                result.addAll(expanding.transform(one));
            }
            return result;
        };
    }

    private LanguageModelQueryRouter buildLlmRouter() {
        Map<ContentRetriever, String> map = new LinkedHashMap<>();
        map.put(vectorRetriever(), "本地知识库向量检索，回答已有语料");
        ContentRetriever web = webRetrieverOrNull();
        if (web != null) {
            map.put(web, "互联网实时搜索，回答最新/今天/当前的信息");
        }
        return LanguageModelQueryRouter.builder()
                .chatModel(chatModel)
                .retrieverToDescription(map)
                .build();
    }
}
