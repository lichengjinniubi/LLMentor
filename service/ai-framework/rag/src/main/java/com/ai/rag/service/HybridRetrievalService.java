package com.ai.rag.service;

import com.ai.rag.service.RrfFusion.FusedDocument;
import com.ai.rag.service.RrfFusion.RankedDocument;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.List;

/**
 * 轻量混合检索：向量召回（PgVector） + 关键词召回（Lucene BM25） → RRF 融合。
 * 任意一路失败时自动降级为另一路，不影响整体可用性。
 */
@Service
public class HybridRetrievalService {

    private static final Logger log = LoggerFactory.getLogger(HybridRetrievalService.class);

    private static final int RECALL_TOP_K = 20;
    private static final int RRF_K = 60;

    private final EmbeddingService embeddingService;
    private final LuceneBm25IndexService bm25IndexService;

    public HybridRetrievalService(EmbeddingService embeddingService,
                                  LuceneBm25IndexService bm25IndexService) {
        this.embeddingService = embeddingService;
        this.bm25IndexService = bm25IndexService;
    }

    public HybridSearchResult search(String query, int topK) {
        List<RankedDocument> vectorDocs = vectorRecall(query);
        List<RankedDocument> keywordDocs = keywordRecall(query);
        List<FusedDocument> fused = RrfFusion.fuse(RRF_K, topK,
                List.of(vectorDocs, keywordDocs),
                List.of("vector", "bm25"));
        log.info("混合检索完成，query={}，向量召回 {} 条，关键词召回 {} 条，融合后 {} 条",
                query, vectorDocs.size(), keywordDocs.size(), fused.size());
        return new HybridSearchResult(query, vectorDocs.size(), keywordDocs.size(), fused);
    }

    private List<RankedDocument> vectorRecall(String query) {
        try {
            // 混合检索不做相似度阈值过滤，避免向量路候选过少
            List<Document> documents = embeddingService.similaritySearch(SearchRequest.builder()
                    .query(query)
                    .topK(RECALL_TOP_K)
                    .similarityThreshold(0.0)
                    .build());
            return documents.stream()
                    .map(doc -> new RankedDocument(doc.getId(), doc.getText()))
                    .toList();
        } catch (Exception e) {
            log.warn("向量召回失败，降级为仅关键词召回：{}", e.getMessage());
            return Collections.emptyList();
        }
    }

    private List<RankedDocument> keywordRecall(String query) {
        return bm25IndexService.search(query, RECALL_TOP_K).stream()
                .map(hit -> new RankedDocument(hit.id(), hit.content()))
                .toList();
    }

    /**
     * 混合检索结果。
     */
    public record HybridSearchResult(String query, int vectorCount, int bm25Count,
                                     List<FusedDocument> documents) {
    }
}
