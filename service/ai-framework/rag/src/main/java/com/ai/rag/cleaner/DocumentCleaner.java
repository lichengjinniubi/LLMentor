package com.ai.rag.cleaner;

import org.springframework.ai.document.Document;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 文档清洗工具：统一空白、去掉乱码/特殊符号、去除重复段落。
 */
public class DocumentCleaner {

    public static List<Document> cleanDocuments(List<Document> documents) {
        if (documents == null || documents.isEmpty()) {
            return documents;
        }

        List<Document> cleaned = new ArrayList<>(documents.size());
        for (Document doc : documents) {
            if (doc == null || doc.getText() == null) {
                cleaned.add(doc);
                continue;
            }

            String text = doc.getText();

            // 1. 去掉多余空白字符（空格、制表符、换行等）
            text = text.replaceAll("\\s+", " ").trim();

            // 2. 去掉无意义的乱码或特殊符号
            text = text.replaceAll("[^\\p{L}\\p{N}\\p{P}\\p{Z}\\n]", "");

            // 3. 按换行拆分段落，去除重复段落
            Set<String> seen = new LinkedHashSet<>();
            for (String para : text.split("\\n+")) {
                String trimmed = para.trim();
                if (!trimmed.isEmpty()) {
                    seen.add(trimmed);
                }
            }

            text = String.join("\n", seen);

            // 保留原 id 和 metadata（如 fileName、chunk_index 等），否则清洗后元数据全部丢失
            cleaned.add(new Document(doc.getId(), text, new HashMap<>(doc.getMetadata())));
        }
        return cleaned;
    }
}
