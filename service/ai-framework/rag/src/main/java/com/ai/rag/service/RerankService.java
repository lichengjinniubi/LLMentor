package com.ai.rag.service;

import com.ai.rag.service.RrfFusion.FusedDocument;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.List;

/**
 * 基于 DashScope qwen3-rerank 的重排序。
 * 对 RRF 融合后的候选做 query-document 相关性打分，再按分数取 topK。
 * 未配置 api-key 时不参与排序；调用失败由上层降级回 RRF 顺序。
 */
@Service
public class RerankService {

    private static final Logger log = LoggerFactory.getLogger(RerankService.class);

    private final boolean enabled;
    private final String apiKey;
    private final String endpoint;
    private final String model;
    private final String instruct;
    private final RestTemplate restTemplate;

    public RerankService(
            @Value("${rag.rerank.enabled:true}") boolean enabled,
            @Value("${rag.rerank.api-key:}") String apiKey,
            @Value("${rag.rerank.endpoint:https://dashscope.aliyuncs.com/api/v1/services/rerank/text-rerank/text-rerank}") String endpoint,
            @Value("${rag.rerank.model:qwen3-rerank}") String model,
            @Value("${rag.rerank.instruct:Given a web search query, retrieve relevant passages that answer the query.}") String instruct,
            @Value("${rag.rerank.connect-timeout-ms:5000}") int connectTimeoutMs,
            @Value("${rag.rerank.read-timeout-ms:10000}") int readTimeoutMs) {
        this.enabled = enabled;
        this.apiKey = apiKey;
        this.endpoint = endpoint;
        this.model = model;
        this.instruct = instruct;
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(connectTimeoutMs);
        requestFactory.setReadTimeout(readTimeoutMs);
        this.restTemplate = new RestTemplate(requestFactory);
    }

    /**
     * 只有开关打开且配置了 api-key 时才真正调用重排序服务。
     */
    public boolean isEnabled() {
        return enabled && StringUtils.hasText(apiKey);
    }

    /**
     * 对候选文档重新打分排序并返回前 topK 条。
     * score 会被替换为重排序模型给出的 relevance_score，其余字段保持不变。
     * 调用失败或返回空结果时抛出异常，由调用方决定是否降级。
     */
    public List<FusedDocument> rerank(String query, List<FusedDocument> candidates, int topK) {
        if (!isEnabled() || candidates == null || candidates.isEmpty() || topK <= 0) {
            return candidates == null ? List.of() : candidates.stream().limit(Math.max(topK, 0)).toList();
        }

        List<String> documents = candidates.stream()
                .map(FusedDocument::content)
                .toList();
        int topN = Math.min(topK, documents.size());

        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey);
        headers.setContentType(MediaType.APPLICATION_JSON);

        RerankRequest requestBody = new RerankRequest(model,
                new RerankInput(query, documents),
                new RerankParameters(true, topN, instruct));

        ResponseEntity<RerankResponse> response = restTemplate.postForEntity(
                endpoint, new HttpEntity<>(requestBody, headers), RerankResponse.class);
        RerankResponse body = response.getBody();
        if (body == null || body.output() == null || body.output().results() == null
                || body.output().results().isEmpty()) {
            throw new IllegalStateException("重排序返回空结果");
        }

        List<FusedDocument> reranked = new ArrayList<>(topN);
        for (RerankResult result : body.output().results()) {
            FusedDocument matched = match(candidates, result);
            if (matched == null) {
                continue;
            }
            double score = result.relevanceScore() != null
                    ? result.relevanceScore()
                    : result.score() != null ? result.score() : matched.score();
            reranked.add(new FusedDocument(matched.id(), matched.content(), score, matched.sources()));
            if (reranked.size() >= topN) {
                break;
            }
        }

        if (reranked.isEmpty()) {
            throw new IllegalStateException("重排序结果无法匹配到候选文档");
        }
        log.info("重排序完成，query={}，候选 {} 条，返回 {} 条", query, candidates.size(), reranked.size());
        return reranked;
    }

    private FusedDocument match(List<FusedDocument> candidates, RerankResult result) {
        Integer index = result.index();
        if (index != null && index >= 0 && index < candidates.size()) {
            return candidates.get(index);
        }
        String text = result.document() == null ? null : result.document().text();
        if (text != null) {
            for (FusedDocument candidate : candidates) {
                if (text.equals(candidate.content())) {
                    return candidate;
                }
            }
        }
        return null;
    }

    private record RerankRequest(String model, RerankInput input, RerankParameters parameters) {
    }

    private record RerankInput(String query, List<String> documents) {
    }

    private record RerankParameters(@JsonProperty("return_documents") boolean returnDocuments,
                                    @JsonProperty("top_n") int topN,
                                    String instruct) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record RerankResponse(Output output) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Output(List<RerankResult> results) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record RerankResult(Integer index,
                                @JsonProperty("relevance_score") Double relevanceScore,
                                Double score,
                                DocumentText document) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record DocumentText(String text) {
    }
}
