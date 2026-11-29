package com.ai.rag.reader;

import org.springframework.ai.document.Document;
import org.springframework.ai.reader.ExtractedTextFormatter;
import org.springframework.ai.reader.pdf.PagePdfDocumentReader;
import org.springframework.ai.reader.pdf.config.PdfDocumentReaderConfig;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

import java.io.File;
import java.io.IOException;
import java.util.List;

@Service
public class PdfReaderStrategy implements DocumentReaderStrategy {

    @Override
    public boolean supports(File file) {
        String name = file.getName().toLowerCase();
        return name.endsWith(".pdf");
    }

    @Override
    public List<Document> read(File file) throws IOException {
        Resource resource = new FileSystemResource(file);
        PdfDocumentReaderConfig config = PdfDocumentReaderConfig.builder()
                // 忽略顶部 50 个单位的页眉
                .withPageTopMargin(50)
                // 忽略底部 50 个单位的页脚
                .withPageBottomMargin(50)
                // 每一页作为一个 Document
                .withPagesPerDocument(1)
                .withPageExtractedTextFormatter(new ExtractedTextFormatter.Builder()
                        // 每页再额外删掉前 0 行
                        .withNumberOfTopTextLinesToDelete(0)
                        .build())
                .build();

        // 按页读取：不依赖 PDF 目录（TOC），没有书签的 PDF 也能读
        return new PagePdfDocumentReader(resource, config).get();
    }
}
