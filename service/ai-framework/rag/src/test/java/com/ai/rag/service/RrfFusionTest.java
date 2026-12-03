package com.ai.rag.service;

import com.ai.rag.service.RrfFusion.FusedDocument;
import com.ai.rag.service.RrfFusion.RankedDocument;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RrfFusionTest {

    @Test
    void shouldFuseByReciprocalRank() {
        List<RankedDocument> vectorRanks = List.of(
                new RankedDocument("A", "doc-a"),
                new RankedDocument("B", "doc-b"),
                new RankedDocument("C", "doc-c"));
        List<RankedDocument> bm25Ranks = List.of(
                new RankedDocument("C", "doc-c"),
                new RankedDocument("D", "doc-d"));

        List<FusedDocument> fused = RrfFusion.fuse(60, 4,
                List.of(vectorRanks, bm25Ranks),
                List.of("vector", "bm25"));

        assertEquals(4, fused.size());
        // C 在两路都命中，应排在第一位
        assertEquals("C", fused.get(0).id());
        assertTrue(fused.get(0).sources().containsAll(List.of("vector", "bm25")));
        assertEquals(1.0 / 61 + 1.0 / 63, fused.get(0).score(), 1e-9);
        // 只命中单路的 A 排在 B 之前
        assertEquals("A", fused.get(1).id());
        assertEquals("B", fused.get(2).id());
        assertEquals("D", fused.get(3).id());
    }

    @Test
    void shouldDeduplicateSameDocumentAcrossLists() {
        List<FusedDocument> fused = RrfFusion.fuse(60, 10,
                List.of(List.of(new RankedDocument("X", "x")),
                        List.of(new RankedDocument("X", "x"))),
                List.of("vector", "bm25"));

        assertEquals(1, fused.size());
        assertEquals(2.0 / 61, fused.get(0).score(), 1e-9);
    }
}
