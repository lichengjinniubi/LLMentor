package com.ai.rag.service;

import com.ai.rag.service.HybridRetrievalService.HybridSearchResult;
import com.ai.rag.service.LuceneBm25IndexService.Bm25Hit;
import com.ai.rag.service.RrfFusion.FusedDocument;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class HybridRetrievalServiceTest {

    @Test
    void shouldRerankOnLargerCandidateSetAndKeepTopK() {
        EmbeddingService embeddingService = mock(EmbeddingService.class);
        LuceneBm25IndexService bm25IndexService = mock(LuceneBm25IndexService.class);
        RerankService rerankService = mock(RerankService.class);

        when(embeddingService.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(
                new Document("a", "doc-a", Map.of()),
                new Document("b", "doc-b", Map.of())));
        when(bm25IndexService.search(anyString(), anyInt())).thenReturn(List.of(
                new Bm25Hit("b", "doc-b", 1.0),
                new Bm25Hit("c", "doc-c", 0.5)));
        when(rerankService.isEnabled()).thenReturn(true);
        when(rerankService.rerank(anyString(), anyList(), eq(1))).thenAnswer(invocation -> {
            List<FusedDocument> candidates = invocation.getArgument(1);
            List<FusedDocument> reversed = new ArrayList<>(candidates);
            java.util.Collections.reverse(reversed);
            return reversed.subList(0, 1);
        });

        HybridRetrievalService service = new HybridRetrievalService(
                embeddingService, bm25IndexService, rerankService, 20);

        HybridSearchResult result = service.search("query", 1);

        ArgumentCaptor<List<FusedDocument>> captor = ArgumentCaptor.forClass(List.class);
        verify(rerankService).rerank(eq("query"), captor.capture(), eq(1));
        // 开启重排序后，RRF 应融合出完整候选集（3 条），而不是只给 topK（1 条）
        assertEquals(3, captor.getValue().size());
        assertTrue(result.reranked());
        assertEquals(1, result.documents().size());
    }

    @Test
    void shouldFallbackToRrfOrderWhenRerankFails() {
        EmbeddingService embeddingService = mock(EmbeddingService.class);
        LuceneBm25IndexService bm25IndexService = mock(LuceneBm25IndexService.class);
        RerankService rerankService = mock(RerankService.class);

        when(embeddingService.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(
                new Document("a", "doc-a", Map.of())));
        when(bm25IndexService.search(anyString(), anyInt())).thenReturn(List.of(
                new Bm25Hit("b", "doc-b", 1.0)));
        when(rerankService.isEnabled()).thenReturn(true);
        when(rerankService.rerank(anyString(), anyList(), anyInt()))
                .thenThrow(new IllegalStateException("rerank unavailable"));

        HybridRetrievalService service = new HybridRetrievalService(
                embeddingService, bm25IndexService, rerankService, 20);

        HybridSearchResult result = service.search("query", 1);

        assertFalse(result.reranked());
        assertEquals(1, result.documents().size());
    }
}
