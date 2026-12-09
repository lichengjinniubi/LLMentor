package com.ai.langchain4j.config;

import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.openai.OpenAiEmbeddingModel;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.inmemory.InMemoryEmbeddingStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 模块化 RAG 的基础设施配置：向量模型 + 向量库。
 *
 * <p>LangChain4j 的 RAG 检索（{@code EmbeddingStoreContentRetriever}）需要两样东西：
 * <ol>
 *   <li><b>EmbeddingModel</b> —— 把文本（用户问题、待入库片段）转成向量；</li>
 *   <li><b>EmbeddingStore</b> —— 存向量、做相似度搜索的「向量数据库」。</li>
 * </ol>
 * 这两者是 RAG 的「老朋友」，课程在前面的章节反复强调过。
 *
 * <p>这里向量模型复用百炼（DashScope）的 OpenAI 兼容接口，和模块已有的 chatModel 共用同一个 API Key；
 * 向量库默认用 langchain4j 内置的 {@link InMemoryEmbeddingStore}（重启即清空，适合学习演示），
 * 切换到 PgVector 等持久化实现的方法见 docs/模块化RAG.md。
 */
@Configuration
public class RagConfig {

    /**
     * 复用 application.yml 里 chat-model 已配置的百炼 Key。
     * 百炼的兼容模式（compatible-mode）下，同一个 Key 既能调对话模型也能调 embedding 模型。
     */
    @Value("${langchain4j.open-ai.chat-model.api-key}")
    private String dashscopeApiKey;

    /** embedding 模型名，默认 text-embedding-v3（百炼兼容模式支持）。可用环境变量 EMBEDDING_MODEL 覆盖。 */
    @Value("${langchain4j.rag.embedding.model:${EMBEDDING_MODEL:text-embedding-v3}}")
    private String embeddingModelName;

    /** 向量维度，需与模型一致。text-embedding-v3 默认 1024 维。 */
    @Value("${langchain4j.rag.embedding.dimensions:1024}")
    private Integer dimensions;

    /**
     * 向量模型 Bean。
     * 走百炼 OpenAI 兼容端点：https://dashscope.aliyuncs.com/compatible-mode/v1
     * 注意这是「手动装配」，因为 langchain4j-open-ai-spring-boot-starter 默认只自动装配 chat-model，
     * yml 里没有 embedding-model 配置段，所以需要自己声明。
     */
    @Bean
    public EmbeddingModel embeddingModel() {
        return OpenAiEmbeddingModel.builder()
                .apiKey(dashscopeApiKey)
                .baseUrl("https://dashscope.aliyuncs.com/compatible-mode/v1")
                .modelName(embeddingModelName)
                .dimensions(dimensions)
                .build();
    }

    /**
     * 向量库 Bean。默认用内存实现 {@link InMemoryEmbeddingStore}：
     * <ul>
     *   <li>零外部依赖，启动即用，最适合跟着课程跑通流程；</li>
     *   <li>数据存在 JVM 堆内存里，应用重启就没了，需重新 /rag/ingest；</li>
     *   <li>要持久化可换成 PgVectorEmbeddingStore（见文档「切换到 PgVector」）。</li>
     * </ul>
     * 泛型参数 TextSegment 表示：每条向量对应绑定的原始文本片段。
     */
    @Bean
    public EmbeddingStore<TextSegment> embeddingStore() {
        return new InMemoryEmbeddingStore<>();
    }
}
