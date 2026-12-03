package com.ai.rag.service;

import com.ai.rag.service.LuceneBm25IndexService.Bm25Hit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LuceneBm25IndexServiceTest {

    private LuceneBm25IndexService indexService;

    @BeforeEach
    void setUp() {
        // 传入 null JdbcTemplate，跳过数据库加载，只验证索引与检索能力
        indexService = new LuceneBm25IndexService(null, "vector_st");
        indexService.addDocuments(List.of(
                new Document("a", "运行优化函数使用案例 星格量化投资技术研究所", Map.of()),
                new Document("b", "减少盘整行情中的交易次数，很多趋势模型在行情出现趋势的时候可以抓住趋势", Map.of()),
                new Document("c", "Netty 长连接与内存管理，处理海量连接时需要注意堆外内存", Map.of())));
    }

    @AfterEach
    void tearDown() {
        indexService.close();
    }

    @Test
    void shouldSearchChineseByKeyword() {
        List<Bm25Hit> hits = indexService.search("盘整行情", 5);
        assertFalse(hits.isEmpty());
        assertEquals("b", hits.get(0).id());
    }

    @Test
    void shouldSearchEnglishIdentifier() {
        List<Bm25Hit> hits = indexService.search("Netty", 5);
        assertFalse(hits.isEmpty());
        assertEquals("c", hits.get(0).id());
    }

    @Test
    void shouldReturnEmptyForUnknownKeyword() {
        assertTrue(indexService.search("zzzqqqunknown", 5).isEmpty());
    }

    @Test
    void shouldUpdateInsteadOfDuplicating() {
        indexService.addDocuments(List.of(new Document("a", "运行优化函数使用案例 更新后的内容", Map.of())));
        assertEquals(3, indexService.size());
        List<Bm25Hit> hits = indexService.search("更新后的内容", 5);
        assertFalse(hits.isEmpty());
        assertEquals("a", hits.get(0).id());
    }
}
