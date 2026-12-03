package com.ai.rag.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.stereotype.Service;
import org.springframework.util.CollectionUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * 向量化 + 写入向量库。
 */
@Service
public class EmbeddingService {

    private static final Logger log = LoggerFactory.getLogger(EmbeddingService.class);

    /**
     * 不同 embedding 模型的单次批量大小有限制（text-embedding-v4 为 10），这里留出余量取 9。
     * 注意：max-document-batch-size 只控制入库批次，不控制调用向量模型的批次，所以需要在这里分批。
     */
    private static final int EMBED_BATCH_SIZE = 9;

    private final EmbeddingModel embeddingModel;
    private final VectorStore vectorStore;
    private final LuceneBm25IndexService bm25IndexService;

    public EmbeddingService(EmbeddingModel embeddingModel, VectorStore vectorStore,
                            LuceneBm25IndexService bm25IndexService) {
        this.embeddingModel = embeddingModel;
        this.vectorStore = vectorStore;
        this.bm25IndexService = bm25IndexService;
    }

    /**
     * 只做向量化，返回每个文档对应的向量。
     */
    public List<float[]> embed(List<Document> documents) {
        if (CollectionUtils.isEmpty(documents)) {
            return new ArrayList<>();
        }
        return documents.stream()
                .map(document -> embeddingModel.embed(document.getText()))
                .toList();
    }

    /**
     * 向量化并写入向量库（VectorStore#add 内部会再调用 EmbeddingModel 做向量化）。
     */
    public void embedAndStore(List<Document> documents) {
        if (CollectionUtils.isEmpty(documents)) {
            return;
        }
        for (int i = 0; i < documents.size(); i += EMBED_BATCH_SIZE) {
            List<Document> batch = documents.subList(i, Math.min(i + EMBED_BATCH_SIZE, documents.size()));
            vectorStore.add(batch);
            // 同步更新关键词索引，保证混合检索两路数据一致；索引失败不影响向量入库
            try {
                bm25IndexService.addDocuments(batch);
            } catch (Exception e) {
                log.warn("同步 BM25 索引失败，批次起始下标：{}", i, e);
            }
        }
    }


    private static final int DEFAULT_TOP_K = 5;
    private static final double DEFAULT_SIMILARITY_THRESHOLD = 0.5;

    public List<Document> similaritySearch(String query) {
        return vectorStore.similaritySearch(SearchRequest
                .builder()
                .query(query)
                .topK(DEFAULT_TOP_K)
                .similarityThreshold(DEFAULT_SIMILARITY_THRESHOLD)
                .build());
    }

    public List<Document> similaritySearch(SearchRequest searchRequest) {
        return vectorStore.similaritySearch(searchRequest);
    }
}
