package com.ai.rag.controller;

import com.ai.rag.service.HybridRetrievalService;
import com.ai.rag.service.HybridRetrievalService.HybridSearchResult;
import com.ai.rag.service.LuceneBm25IndexService;
import com.ai.rag.service.RrfFusion.FusedDocument;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 混合检索：向量召回 + BM25 关键词召回，RRF 融合后送大模型。
 */
@RestController
@RequestMapping("/rag/hybrid")
public class RagHybridController {

    private static final String PROMPT_TEMPLATE = """
            请基于以下提供的参考文档内容，回答用户的问题。
            如果参考文档中没有相关信息，请直接说明"没有找到相关信息"，不要编造内容。

            参考文档:
            {documents}

            用户问题: {question}
            """;

    private final HybridRetrievalService hybridRetrievalService;
    private final LuceneBm25IndexService bm25IndexService;
    private final ChatModel chatModel;

    public RagHybridController(HybridRetrievalService hybridRetrievalService,
                               LuceneBm25IndexService bm25IndexService,
                               ChatModel chatModel) {
        this.hybridRetrievalService = hybridRetrievalService;
        this.bm25IndexService = bm25IndexService;
        this.chatModel = chatModel;
    }

    /**
     * 只做混合召回，返回融合结果及各路召回数量，便于对比效果。
     */
    @GetMapping("/query")
    public HybridSearchResult query(@RequestParam String query,
                                    @RequestParam(defaultValue = "5") int topK) {
        return hybridRetrievalService.search(query, topK);
    }

    /**
     * 混合召回 + 大模型生成回答。
     */
    @GetMapping("/chat")
    public String chat(@RequestParam String query,
                       @RequestParam(defaultValue = "5") int topK) {
        HybridSearchResult result = hybridRetrievalService.search(query, topK);
        List<FusedDocument> documents = result.documents();
        if (documents.isEmpty()) {
            return "没有找到相关信息";
        }
        String documentContent = documents.stream()
                .map(FusedDocument::content)
                .collect(Collectors.joining("\n\n=========文档分隔线===========\n\n"));

        PromptTemplate promptTemplate = new PromptTemplate(PROMPT_TEMPLATE);
        Prompt prompt = promptTemplate.create(Map.of("documents", documentContent, "question", query));
        return chatModel.call(prompt).getResult().getOutput().getText();
    }

    /**
     * 从向量表全量重建关键词索引（向量库数据变化后可手动触发）。
     */
    @PostMapping("/rebuild")
    public String rebuild() {
        int count = bm25IndexService.rebuildFromDatabase();
        return "BM25 索引重建完成，文档数=" + count;
    }

    /**
     * 查看关键词索引规模，用于确认索引是否就绪。
     */
    @GetMapping("/stats")
    public Map<String, Object> stats() {
        return Map.of("bm25Documents", bm25IndexService.size());
    }
}
