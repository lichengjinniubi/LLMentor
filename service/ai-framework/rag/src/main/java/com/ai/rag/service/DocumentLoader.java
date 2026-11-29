package com.ai.rag.service;

import com.ai.rag.reader.DocumentReaderFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Collections;
import java.util.List;

/**
 * 待向量化文档的读取入口。
 */
@Service
public class DocumentLoader {

    private static final Logger log = LoggerFactory.getLogger(DocumentLoader.class);

    private final DocumentReaderFactory documentReaderFactory;

    /**
     * 待读取的文档路径（application.yml 中的 rag.doc.path）。
     */
    @Value("${rag.doc.path:}")
    private String docPath;

    public DocumentLoader(DocumentReaderFactory documentReaderFactory) {
        this.documentReaderFactory = documentReaderFactory;
    }

    /**
     * 按文件后缀选择对应的 Reader 策略读取文档。
     * 支持：txt / tex / text、md、html / htm、pdf、doc / docx、json。
     */
    public List<Document> load() {
        if (!StringUtils.hasText(docPath)) {
            log.warn("未配置 rag.doc.path，跳过文档读取");
            return Collections.emptyList();
        }
        File file = new File(docPath);
        if (!file.exists()) {
            log.warn("文档不存在：{}", file.getAbsolutePath());
            return Collections.emptyList();
        }
        try {
            return documentReaderFactory.read(file);
        } catch (IOException e) {
            throw new UncheckedIOException("读取文档失败: " + docPath, e);
        }
    }
}
