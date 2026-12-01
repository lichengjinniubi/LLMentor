package com.ai.rag.controller;

import com.ai.rag.cleaner.DocumentCleaner;
import com.ai.rag.service.DocumentLoader;
import com.ai.rag.service.EmbeddingService;
import org.springframework.ai.document.Document;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.util.CollectionUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 触发文档读取 -> 分片 -> 向量化 -> 写入向量库。
 */
@RestController
@RequestMapping("/rag")
public class RagController {

    private final DocumentLoader documentLoader;
    private final EmbeddingService embeddingService;

    public RagController(DocumentLoader documentLoader, EmbeddingService embeddingService) {
        this.documentLoader = documentLoader;
        this.embeddingService = embeddingService;
    }

    @GetMapping("/embed")
    public String embed() {
        List<Document> documents = documentLoader.load();
        if (CollectionUtils.isEmpty(documents)) {
            return "未读取到文档，请先在 DocumentLoader#load 中补充文档读取逻辑";
        }

        // 清洗并分段：先清洗原文，分片后再清洗一次
        List<Document> cleanedDocuments = DocumentCleaner.cleanDocuments(documents);

        TokenTextSplitter splitter = TokenTextSplitter.builder()
                .withChunkSize(300)
                .withMinChunkSizeChars(100)
                .withMinChunkLengthToEmbed(5)
                .withKeepSeparator(true)
                .build();
        List<Document> chunks = DocumentCleaner.cleanDocuments(splitter.apply(cleanedDocuments));

        embeddingService.embedAndStore(chunks);
        return "success, chunks=" + chunks.size();
    }
}
