package com.ai.rag.service;

import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.cn.smart.SmartChineseAnalyzer;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.StoredField;
import org.apache.lucene.document.StringField;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.Term;
import org.apache.lucene.queryparser.classic.QueryParser;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.TopDocs;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.apache.lucene.store.Directory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * 基于 Lucene 内存索引的 BM25 关键词检索。
 * 索引数据来源于 PgVector 的向量表，启动时全量加载，新增文档时增量更新。
 */
@Service
public class LuceneBm25IndexService {

    private static final Logger log = LoggerFactory.getLogger(LuceneBm25IndexService.class);

    private final JdbcTemplate jdbcTemplate;
    private final String tableName;
    private final Analyzer analyzer;
    private final Directory directory;
    private final IndexWriter writer;
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
    private DirectoryReader reader;

    public LuceneBm25IndexService(JdbcTemplate jdbcTemplate,
                                  @Value("${spring.ai.vectorstore.pgvector.table-name:vector_st}") String tableName) {
        this.jdbcTemplate = jdbcTemplate;
        this.tableName = tableName;
        try {
            this.analyzer = new SmartChineseAnalyzer();
            this.directory = new ByteBuffersDirectory();
            IndexWriterConfig config = new IndexWriterConfig(analyzer);
            config.setOpenMode(IndexWriterConfig.OpenMode.CREATE_OR_APPEND);
            this.writer = new IndexWriter(directory, config);
            this.reader = DirectoryReader.open(writer);
        } catch (IOException e) {
            throw new UncheckedIOException("初始化 BM25 索引失败", e);
        }
        rebuildFromDatabase();
    }

    /**
     * 从向量表全量重建关键词索引。
     *
     * @return 索引文档数
     */
    public int rebuildFromDatabase() {
        if (jdbcTemplate == null) {
            return size();
        }
        String table = tableName.replaceAll("[^a-zA-Z0-9_]", "");
        String sql = "select id::text as id, content from " + table;
        lock.writeLock().lock();
        try {
            List<Object[]> rows = jdbcTemplate.query(sql,
                    (rs, rowNum) -> new Object[]{rs.getString("id"), rs.getString("content")});
            writer.deleteAll();
            for (Object[] row : rows) {
                indexDocument(String.valueOf(row[0]), (String) row[1], null);
            }
            writer.commit();
            refreshReader();
            log.info("BM25 索引重建完成，共 {} 条", rows.size());
            return rows.size();
        } catch (Exception e) {
            log.warn("从向量表重建 BM25 索引失败，表名：{}", table, e);
            return size();
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * 增量写入关键词索引，文档 id 需与向量库保持一致。
     */
    public void addDocuments(List<org.springframework.ai.document.Document> documents) {
        if (documents == null || documents.isEmpty()) {
            return;
        }
        lock.writeLock().lock();
        try {
            for (org.springframework.ai.document.Document document : documents) {
                Object fileName = document.getMetadata().get("fileName");
                indexDocument(document.getId(), document.getText(),
                        fileName == null ? null : fileName.toString());
            }
            writer.commit();
            refreshReader();
        } catch (IOException e) {
            throw new UncheckedIOException("增量更新 BM25 索引失败", e);
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * 关键词检索。
     */
    public List<Bm25Hit> search(String queryText, int topK) {
        if (queryText == null || queryText.isBlank() || topK <= 0) {
            return Collections.emptyList();
        }
        lock.readLock().lock();
        try {
            if (reader == null) {
                return Collections.emptyList();
            }
            IndexSearcher searcher = new IndexSearcher(reader);
            QueryParser parser = new QueryParser("content", analyzer);
            parser.setDefaultOperator(QueryParser.Operator.OR);
            Query query = parser.parse(QueryParser.escape(queryText));
            TopDocs topDocs = searcher.search(query, topK);
            List<Bm25Hit> hits = new ArrayList<>(topDocs.scoreDocs.length);
            for (ScoreDoc scoreDoc : topDocs.scoreDocs) {
                org.apache.lucene.document.Document doc = searcher.doc(scoreDoc.doc);
                hits.add(new Bm25Hit(doc.get("id"), doc.get("content"), scoreDoc.score));
            }
            return hits;
        } catch (Exception e) {
            log.warn("BM25 检索失败，query={}", queryText, e);
            return Collections.emptyList();
        } finally {
            lock.readLock().unlock();
        }
    }

    public int size() {
        lock.readLock().lock();
        try {
            return reader == null ? 0 : reader.numDocs();
        } catch (Exception e) {
            return 0;
        } finally {
            lock.readLock().unlock();
        }
    }

    private void indexDocument(String id, String content, String fileName) throws IOException {
        org.apache.lucene.document.Document doc = new org.apache.lucene.document.Document();
        doc.add(new StringField("id", id == null ? "" : id, Field.Store.YES));
        doc.add(new TextField("content", content == null ? "" : content, Field.Store.YES));
        if (fileName != null) {
            doc.add(new StoredField("fileName", fileName));
        }
        writer.updateDocument(new Term("id", id == null ? "" : id), doc);
    }

    private void refreshReader() throws IOException {
        DirectoryReader oldReader = reader;
        reader = DirectoryReader.open(writer);
        if (oldReader != null) {
            oldReader.close();
        }
    }

    @PreDestroy
    public void close() {
        lock.writeLock().lock();
        try {
            if (reader != null) {
                reader.close();
                reader = null;
            }
            writer.close();
            directory.close();
            analyzer.close();
        } catch (IOException e) {
            log.warn("关闭 BM25 索引失败", e);
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * 关键词检索命中结果。
     */
    public record Bm25Hit(String id, String content, double score) {
    }
}
