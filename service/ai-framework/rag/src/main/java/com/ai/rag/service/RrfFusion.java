package com.ai.rag.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Reciprocal Rank Fusion（RRF）：按名次融合多路召回结果，无需做分数量纲对齐。
 * score(d) = Σ 1 / (k + rank)，rank 从 1 开始。
 */
public final class RrfFusion {

    public static final int DEFAULT_K = 60;

    private RrfFusion() {
    }

    /**
     * @param k           平滑常数，常用 60
     * @param topK        融合后返回条数
     * @param rankedLists 多路召回的已排序结果
     * @param sourceNames 与 rankedLists 一一对应的来源名称
     */
    public static List<FusedDocument> fuse(int k, int topK,
                                           List<List<RankedDocument>> rankedLists,
                                           List<String> sourceNames) {
        Map<String, Accumulator> merged = new LinkedHashMap<>();
        for (int listIndex = 0; listIndex < rankedLists.size(); listIndex++) {
            List<RankedDocument> ranked = rankedLists.get(listIndex);
            if (ranked == null) {
                continue;
            }
            String source = listIndex < sourceNames.size() ? sourceNames.get(listIndex) : "unknown";
            for (int i = 0; i < ranked.size(); i++) {
                RankedDocument item = ranked.get(i);
                if (item == null || item.id() == null) {
                    continue;
                }
                Accumulator accumulator = merged.computeIfAbsent(item.id(), key -> new Accumulator(item));
                accumulator.score += 1.0 / (k + i + 1);
                accumulator.sources.add(source);
            }
        }
        return merged.values().stream()
                .sorted((left, right) -> Double.compare(right.score, left.score))
                .limit(topK)
                .map(acc -> new FusedDocument(acc.document.id(), acc.document.content(),
                        acc.score, new ArrayList<>(acc.sources)))
                .toList();
    }

    private static final class Accumulator {
        private final RankedDocument document;
        private final Set<String> sources = new LinkedHashSet<>();
        private double score;

        private Accumulator(RankedDocument document) {
            this.document = document;
        }
    }

    /**
     * 单路召回的候选。
     */
    public record RankedDocument(String id, String content) {
    }

    /**
     * 融合后的候选。
     */
    public record FusedDocument(String id, String content, double score, List<String> sources) {
    }
}
