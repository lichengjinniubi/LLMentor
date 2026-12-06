package com.ai.rag.service;

import com.ai.rag.service.RrfFusion.FusedDocument;
import com.ai.rag.service.RrfFusion.RankedDocument;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.List;

/**
 * 轻量混合检索：向量召回（PgVector） + 关键词召回（Lucene BM25） + 图召回（Neo4j） → RRF 融合 →（可选）重排序。
 * 任意一路失败时自动降级为其余路；重排序失败时降级为 RRF 顺序，不影响整体可用性。
 */
@Service
public class HybridRetrievalService {

    private static final Logger log = LoggerFactory.getLogger(HybridRetrievalService.class);

    private static final int RECALL_TOP_K = 20;
    private static final int RRF_K = 60;

    private final EmbeddingService embeddingService;
    private final LuceneBm25IndexService bm25IndexService;
    private final RerankService rerankService;
    private final GraphRagService graphRagService;
    private final int rerankCandidateK;

    public HybridRetrievalService(EmbeddingService embeddingService,
                                  LuceneBm25IndexService bm25IndexService,
                                  RerankService rerankService,
                                  GraphRagService graphRagService,
                                  @Value("${rag.rerank.candidate-k:20}") int rerankCandidateK) {
        this.embeddingService = embeddingService;
        this.bm25IndexService = bm25IndexService;
        this.rerankService = rerankService;
        this.graphRagService = graphRagService;
        this.rerankCandidateK = rerankCandidateK;
    }

    public HybridSearchResult search(String query, int topK) {
        List<RankedDocument> vectorDocs = vectorRecall(query);
        List<RankedDocument> keywordDocs = keywordRecall(query);
        List<RankedDocument> graphDocs = graphRecall(query);

        // 开启重排序时先融合出更大的候选集，交给 rerank 精排后再取 topK
        boolean rerankEnabled = rerankService.isEnabled();
        int candidateK = rerankEnabled ? Math.max(topK, rerankCandidateK) : topK;
        List<FusedDocument> fused = RrfFusion.fuse(RRF_K, candidateK,
                List.of(vectorDocs, keywordDocs, graphDocs),
                List.of("vector", "bm25", "graph"));

        boolean reranked = false;
        if (rerankEnabled && !fused.isEmpty()) {
            try {
                fused = rerankService.rerank(query, fused, topK);
                reranked = true;
            } catch (Exception e) {
                log.warn("重排序失败，降级为 RRF 排序：{}", e.getMessage());
                fused = fused.stream().limit(topK).toList();
            }
        }

        log.info("混合检索完成，query={}，向量召回 {} 条，关键词召回 {} 条，图召回 {} 条，重排序={}，返回 {} 条",
                query, vectorDocs.size(), keywordDocs.size(), graphDocs.size(), reranked, fused.size());
        return new HybridSearchResult(query, vectorDocs.size(), keywordDocs.size(), graphDocs.size(),
                fused, reranked);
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
     * 图召回失败或未开启时返回空列表，RRF 自动退化为向量 + BM25 两路。
     */
    private List<RankedDocument> graphRecall(String query) {
        if (!graphRagService.isAvailable()) {
            return Collections.emptyList();
        }
        try {
            return graphRagService.retrieve(query, RECALL_TOP_K);
        } catch (Exception e) {
            log.warn("图召回失败，降级为向量 + 关键词检索：{}", e.getMessage());
            return Collections.emptyList();
        }
    }

    /**
     * 混合检索结果。
     */
    public record HybridSearchResult(String query, int vectorCount, int bm25Count, int graphCount,
                                     List<FusedDocument> documents, boolean reranked) {
    }
}
