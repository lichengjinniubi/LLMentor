package com.ai.rag.controller;

import com.ai.rag.cleaner.DocumentCleaner;
import com.ai.rag.reader.DocumentReaderFactory;
import com.ai.rag.service.EmbeddingService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;

/**
 * 向量化：单个文本测试 + 按文件路径读取、分片、向量化入库。
 */
@RestController
@RequestMapping("/rag/embedding")
public class RagEmbeddingController {

    private static final Logger log = LoggerFactory.getLogger(RagEmbeddingController.class);

    private final DocumentReaderFactory documentReaderFactory;
    private final EmbeddingService embeddingService;

    public RagEmbeddingController(DocumentReaderFactory documentReaderFactory,
                                  EmbeddingService embeddingService) {
        this.documentReaderFactory = documentReaderFactory;
        this.embeddingService = embeddingService;
    }

    /**
     * 只验证 EmbeddingModel 是否可用，并打印向量维度。
     */
    @GetMapping("/test")
    public String test() {
        List<float[]> vectors = embeddingService.embed(List.of(new Document("test")));
        if (CollectionUtils.isEmpty(vectors) || vectors.get(0) == null) {
            return "embedding 失败：返回结果为空";
        }
        log.info("embedding 维度：{}", vectors.get(0).length);
        return "success, dimensions=" + vectors.get(0).length;
    }

    /**
     * 按文件路径读取文档 -> 分片 -> 向量化并写入向量库。
     */
    @GetMapping("/embed")
    public String embed(@RequestParam(required = false) String filePath) {
        if (!StringUtils.hasText(filePath)) {
            return "filePath 不能为空";
        }
        File file = new File(filePath);
        if (!file.exists()) {
            return "文件不存在：" + file.getAbsolutePath();
        }

        List<Document> documents;
        try {
            documents = documentReaderFactory.read(file);
        } catch (IOException e) {
            throw new UncheckedIOException("读取文档失败: " + filePath, e);
        }
        if (CollectionUtils.isEmpty(documents)) {
            return "未读取到文档内容：" + filePath;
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
        log.info("文档向量化完成，文件：{}，分片数：{}", filePath, chunks.size());
        return "success, chunks=" + chunks.size();
    }


    @GetMapping("/embedWithMetaData")
    public String embedWithMetaData(@RequestParam(required = false) String filePath, @RequestParam(required = false) String fileName) {
        if (!StringUtils.hasText(filePath)) {
            return "filePath 不能为空";
        }
        File file = new File(filePath);
        if (!file.exists()) {
            return "文件不存在：" + file.getAbsolutePath();
        }

        List<Document> documents;
        try {
            documents = documentReaderFactory.read(file);
        } catch (IOException e) {
            throw new UncheckedIOException("读取文档失败: " + filePath, e);
        }
        if (CollectionUtils.isEmpty(documents)) {
            return "未读取到文档内容：" + filePath;
        }

        for (Document document : documents){
            document.getMetadata().put("fileName", fileName);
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
        log.info("文档向量化完成，文件：{}，分片数：{}", filePath, chunks.size());
        return "success, chunks=" + chunks.size();
    }
}
