package com.ai.rag.service;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.ai.rag.generation.augmentation.ContextualQueryAugmenter;
import org.springframework.ai.rag.preretrieval.query.expansion.MultiQueryExpander;
import org.springframework.ai.rag.preretrieval.query.transformation.CompressionQueryTransformer;
import org.springframework.ai.rag.preretrieval.query.transformation.RewriteQueryTransformer;
import org.springframework.ai.rag.preretrieval.query.transformation.TranslationQueryTransformer;
import org.springframework.ai.rag.retrieval.join.ConcatenationDocumentJoiner;
import org.springframework.ai.rag.retrieval.search.VectorStoreDocumentRetriever;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Spring AI 模块化 RAG（Modular RAG）演示服务。
 *
 * <p>对应文档《Spring AI中的Modular RAG支持》：Spring AI 提供了 {@link RetrievalAugmentationAdvisor}，
 * 把 RAG 流程拆成多个可插拔的阶段，按固定顺序串联：</p>
 * <pre>
 *   提问 ──► QueryTransformer（改写/压缩/翻译）
 *        ──► QueryExpander（扩展成多个查询）
 *        ──► DocumentRetriever（向量检索拿文本块）   ← 唯一必需组件
 *        ──► DocumentJoiner（多查询结果合并/去重/排序）
 *        ──► QueryAugmenter（把检索结果拼进提示词）
 *        ──► 大模型生成回答
 * </pre>
 *
 * <p>除了 {@code DocumentRetriever} 是必需的，其余阶段都是可选的，按需组合即可。
 * 本服务为每个阶段都提供了一个独立方法，方便单独验证效果，也提供一个「全流程」方法把所有组件串起来。</p>
 *
 * <p>组件与文档的对应关系：
 * <ul>
 *     <li>{@link VectorStoreDocumentRetriever} —— 文档检索（必需）</li>
 *     <li>{@link CompressionQueryTransformer} —— 多轮对话压缩成独立查询</li>
 *     <li>{@link RewriteQueryTransformer} —— 改写成更利于检索的关键词问法</li>
 *     <li>{@link TranslationQueryTransformer} —— 把问题翻译成文档库的语言</li>
 *     <li>{@link MultiQueryExpander} —— 一个查询扩展成多个语义不同的查询</li>
 *     <li>{@link ConcatenationDocumentJoiner} —— 多查询结果去重 + 按分数排序</li>
 *     <li>{@link ContextualQueryAugmenter} —— 把检索内容拼进最终提示词</li>
 * </ul>
 * </p>
 */
@Service
public class ModularRagService {

    /** 聊天模型，既用于问题改写/扩展（QueryTransformer / QueryExpander 内部要调大模型），也用于最终生成。 */
    private final ChatModel chatModel;

    /** 向量存储，DocumentRetriever 从这里做相似度检索。 */
    private final VectorStore vectorStore;

    /** 复用的 ChatClient，所有对话都通过它发起。 */
    private final ChatClient chatClient;

    public ModularRagService(ChatModel chatModel, VectorStore vectorStore) {
        this.chatModel = chatModel;
        this.vectorStore = vectorStore;
        this.chatClient = ChatClient.builder(chatModel).build();
    }

    /**
     * 给需要调大模型的组件（transformer / expander）提供一个 ChatClient.Builder。
     * 注意每次都 new 一个新的 builder，避免多个组件共享状态。
     */
    private ChatClient.Builder chatClientBuilder() {
        return ChatClient.builder(chatModel);
    }

    /** 默认的向量检索器：topK=5，相似度阈值 0.5。 */
    private VectorStoreDocumentRetriever defaultRetriever() {
        return VectorStoreDocumentRetriever.builder()
                .vectorStore(vectorStore)
                .topK(5)
                .similarityThreshold(0.5)
                .build();
    }

    /**
     * 统一执行入口：把 advisor 挂到 ChatClient 上，可选带上历史消息，然后生成回答。
     * spec 方法每次返回新实例，所以必须用返回值重新赋值，不能只调用不接。
     */
    private String runWithAdvisor(RetrievalAugmentationAdvisor advisor, String userText, List<Message> history) {
        ChatClient.ChatClientRequestSpec spec = chatClient.prompt().advisors(advisor);
        if (history != null && !history.isEmpty()) {
            spec = spec.messages(history);
        }
        return spec.user(userText).call().content();
    }

    // ------------------------------------------------------------------
    // 1. 基础 RAG：只挂 DocumentRetriever，其余阶段用默认实现
    // ------------------------------------------------------------------

    /**
     * 最精简的 RAG：只有向量检索这一步。
     * RetrievalAugmentationAdvisor 的 queryAugmenter 如果不指定，会用默认实现，
     * 所以即使这里只配了 retriever，也能完成「检索 → 拼提示词 → 生成」的完整流程。
     */
    public String chatBasic(String query) {
        RetrievalAugmentationAdvisor advisor = RetrievalAugmentationAdvisor.builder()
                .documentRetriever(defaultRetriever())
                .build();
        return runWithAdvisor(advisor, query, null);
    }

    // ------------------------------------------------------------------
    // 2. 带元数据过滤的 RAG：运行时通过 advisor 参数传入过滤表达式
    // ------------------------------------------------------------------

    /**
     * 检索时只在指定 fileName 的文档里找。
     * 过滤表达式不是在构建 advisor 时写死，而是在调用时通过
     * {@code a.param(VectorStoreDocumentRetriever.FILTER_EXPRESSION, ...)} 动态传入，
     * 这样同一个 advisor 实例可以服务不同 fileName 的请求。
     */
    public String chatWithFilter(String query, String fileName) {
        RetrievalAugmentationAdvisor advisor = RetrievalAugmentationAdvisor.builder()
                .documentRetriever(defaultRetriever())
                .build();
        return chatClient.prompt()
                .advisors(advisor)
                .advisors(a -> a.param(VectorStoreDocumentRetriever.FILTER_EXPRESSION,
                        "fileName == '" + fileName + "'"))
                .user(query)
                .call()
                .content();
    }

    // ------------------------------------------------------------------
    // 3. QueryTransformer：检索前对问题做预处理（三种实现）
    // ------------------------------------------------------------------

    /**
     * CompressionQueryTransformer：多轮对话压缩。
     * 把「历史对话 + 当前问题」总结成一个完整、独立、补全了代词主语的新查询，
     * 解决多轮对话里当前问题带代词（如「他的字是什么」）导致检索不到的问题。
     * 需要通过 messages 把历史对话传进去，transformer 才能拿到上下文。
     */
    public String chatWithCompression(String query, List<Message> history) {
        RetrievalAugmentationAdvisor advisor = RetrievalAugmentationAdvisor.builder()
                .queryTransformers(CompressionQueryTransformer.builder()
                        .chatClientBuilder(chatClientBuilder())
                        .build())
                .documentRetriever(defaultRetriever())
                .build();
        return runWithAdvisor(advisor, query, history);
    }

    /**
     * RewriteQueryTransformer：关键词改写。
     * 把口语化、冗余的问题改写成更利于检索的关键词问法（去掉连接词、介词等）。
     * 它不感知上下文，所以多轮对话里的代词它替换不了——这是和 Compression 的区别。
     */
    public String chatWithRewrite(String query) {
        RetrievalAugmentationAdvisor advisor = RetrievalAugmentationAdvisor.builder()
                .queryTransformers(RewriteQueryTransformer.builder()
                        .chatClientBuilder(chatClientBuilder())
                        .build())
                .documentRetriever(defaultRetriever())
                .build();
        return runWithAdvisor(advisor, query, null);
    }

    /**
     * TranslationQueryTransformer：语言翻译。
     * 当文档库是中文、用户用英文提问（或反之）时，先把问题翻译成文档库的语言再检索，
     * 避免因语言不一致检索不到。targetLanguage 指定目标语言，如 "zh"。
     */
    public String chatWithTranslation(String query, String targetLanguage) {
        RetrievalAugmentationAdvisor advisor = RetrievalAugmentationAdvisor.builder()
                .queryTransformers(TranslationQueryTransformer.builder()
                        .chatClientBuilder(chatClientBuilder())
                        .targetLanguage(targetLanguage)
                        .build())
                .documentRetriever(defaultRetriever())
                .build();
        return runWithAdvisor(advisor, query, null);
    }

    // ------------------------------------------------------------------
    // 4. QueryExpander：一个问题扩展成多个语义不同的问题
    // ------------------------------------------------------------------

    /**
     * MultiQueryExpander：查询扩展。
     * 把用户的一个问题扩展成 numberOfQueries 个语义不同但相关的问题（可选是否保留原始问题），
     * 每个扩展问题都去检索一次，从而提升召回率。
     * 用了扩展就推荐同时挂 DocumentJoiner，把多路结果合并去重。
     */
    public String chatWithExpansion(String query) {
        RetrievalAugmentationAdvisor advisor = RetrievalAugmentationAdvisor.builder()
                .queryExpander(MultiQueryExpander.builder()
                        .chatClientBuilder(chatClientBuilder())
                        .numberOfQueries(3)
                        .includeOriginal(true)
                        .build())
                .documentRetriever(defaultRetriever())
                .documentJoiner(new ConcatenationDocumentJoiner())
                .build();
        return runWithAdvisor(advisor, query, null);
    }

    // ------------------------------------------------------------------
    // 5. 全流程：把所有可选组件都串起来
    // ------------------------------------------------------------------

    /**
     * 完整的 Modular RAG 流水线：
     * QueryExpander → DocumentRetriever → DocumentJoiner → QueryAugmenter → 生成。
     * ContextualQueryAugmenter 负责把检索到的文档内容按模板拼进提示词，
     * allowEmptyContext=true 表示检索不到内容时也允许继续生成（而不是直接中断）。
     */
    public String chatFullPipeline(String query) {
        RetrievalAugmentationAdvisor advisor = RetrievalAugmentationAdvisor.builder()
                .queryExpander(MultiQueryExpander.builder()
                        .chatClientBuilder(chatClientBuilder())
                        .numberOfQueries(3)
                        .includeOriginal(true)
                        .build())
                .documentRetriever(defaultRetriever())
                .documentJoiner(new ConcatenationDocumentJoiner())
                .queryAugmenter(ContextualQueryAugmenter.builder()
                        .allowEmptyContext(true)
                        .build())
                .build();
        return runWithAdvisor(advisor, query, null);
    }

    /**
     * 构造一段演示用的历史对话（《三国演义》场景），用于演示 CompressionQueryTransformer 的效果。
     */
    public List<Message> demoHistory() {
        return List.of(
                new UserMessage("刘备是谁的后人？"),
                new AssistantMessage("中山靖王刘胜之后，汉景帝阁下玄孙。"));
    }
}
