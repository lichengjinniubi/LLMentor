package com.ai.rag.service;

import com.ai.rag.graph.DirectorMoviesDto;
import com.ai.rag.graph.MovieGraphRepository;
import com.ai.rag.service.RrfFusion.RankedDocument;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Graph RAG 图召回服务。
 *
 * <p>核心思路：用问题中的电影名命中图上的种子节点，再沿「电影 → 导演 → 其他电影」做两跳查询，
 * 把得到的关系事实包装成 {@link RankedDocument}，和向量召回、BM25 召回的结果一起交给 RRF 融合。</p>
 *
 * <p>整条链路分三步（对应 Cypher 在 {@link MovieGraphRepository} 里）：
 * <ol>
 *     <li><b>实体定位</b>：{@code findTitlesMentionedIn(query)} —— 从问题里找出提到了哪些电影；</li>
 *     <li><b>两跳遍历</b>：{@code findOtherMoviesBySameDirector(title)} —— 对每部命中的电影，找它导演的其他作品；</li>
 *     <li><b>结果组装</b>：把「导演 + 其他电影」拼成一段可读文本，作为一条图召回文档。</li>
 * </ol>
 * </p>
 *
 * <p>容错设计：图数据库不可用或查询失败时，{@link #retrieve} 返回空列表，
 * 上层 {@code HybridRetrievalService} 会自动退化为向量 + BM25 两路，不影响主链路。
 * 同时为避免每次检索都等待连接超时，失败后会进入一段「退避期」，期间直接跳过图检索。</p>
 */
@Service
public class GraphRagService {

    private static final Logger log = LoggerFactory.getLogger(GraphRagService.class);

    /** 图召回总开关，来自配置 rag.graph.enabled。 */
    private final boolean enabled;
    /** 单次图召回默认返回条数，来自配置 rag.graph.top-k。 */
    private final int defaultTopK;
    /** 图库失败后跳过图检索的时长（毫秒），来自配置 rag.graph.failure-backoff-ms。 */
    private final long failureBackoffMs;
    /** 图查询仓库，封装了两条 Cypher。 */
    private final MovieGraphRepository movieGraphRepository;

    /**
     * 图库连续失败后，在此时间点（毫秒时间戳）之前不再尝试连接，避免每次检索都等连接超时。
     * 用 volatile 修饰是因为可能被多个请求线程读写。
     */
    private volatile long unavailableUntil;

    public GraphRagService(@Value("${rag.graph.enabled:false}") boolean enabled,
                           @Value("${rag.graph.top-k:10}") int defaultTopK,
                           @Value("${rag.graph.failure-backoff-ms:30000}") long failureBackoffMs,
                           MovieGraphRepository movieGraphRepository) {
        this.enabled = enabled;
        // 防御性处理：topK 至少为 1，退避时长至少为 0（不允许负数）
        this.defaultTopK = Math.max(1, defaultTopK);
        this.failureBackoffMs = Math.max(0, failureBackoffMs);
        this.movieGraphRepository = movieGraphRepository;
    }

    /**
     * 是否开启图检索（只反映配置开关，不考虑失败退避）。
     * Controller 判断「能不能初始化数据」时用这个。
     */
    public boolean isEnabled() {
        return enabled;
    }

    /**
     * 当前是否可以真正发起图查询：开关打开 且 不处于失败退避期。
     * 上层 {@code HybridRetrievalService#graphRecall} 用这个决定要不要调 retrieve。
     */
    public boolean isAvailable() {
        return enabled && System.currentTimeMillis() >= unavailableUntil;
    }

    public List<RankedDocument> retrieve(String query) {
        return retrieve(query, defaultTopK);
    }

    /**
     * 图召回主入口。
     *
     * <p>处理流程：
     * <ol>
     *     <li>前置校验：不可用 / query 为空 / topK 非法 → 直接返回空列表；</li>
     *     <li>实体定位：查问题里提到了哪些电影；</li>
     *     <li>两跳遍历：对每部电影查同导演的其他电影，组装成文档；</li>
     *     <li>用 LinkedHashMap 按 id 去重（同一导演的多条结果只保留一条），并限制不超过 topK；</li>
     *     <li>任何异常 → 触发失败退避，返回空列表，由上层降级。</li>
     * </ol>
     * </p>
     *
     * @param query 用户的自然语言问题
     * @param topK  最多返回多少条图召回文档
     * @return 图召回文档列表；无命中或失败时返回空列表（不会返回 null）
     */
    public List<RankedDocument> retrieve(String query, int topK) {
        // 前置校验：任一不满足就不查图，直接返回空
        if (!isAvailable() || !StringUtils.hasText(query) || topK <= 0) {
            return List.of();
        }
        try {
            // ① 实体定位：问题里提到了哪些电影 → 例如 ["十面埋伏"]
            List<String> titles = movieGraphRepository.findTitlesMentionedIn(query);

            // 用 LinkedHashMap 做去重容器：key 是文档 id，value 是文档；
            // LinkedHashMap 保持插入顺序，遍历出来就是命中先后顺序
            Map<String, RankedDocument> documents = new LinkedHashMap<>();

            // ② 对每部命中的电影，做两跳查询找同导演的其他电影
            for (String title : titles) {
                for (DirectorMoviesDto row : movieGraphRepository.findOtherMoviesBySameDirector(title)) {
                    List<String> otherMovies = row.getOtherMovies();
                    // 这个导演没有其他电影就跳过（比如只有一部作品）
                    if (otherMovies == null || otherMovies.isEmpty()) {
                        continue;
                    }
                    // 文档 id 用「graph:电影名:导演名」拼，保证同一导演只生成一条文档
                    String id = "graph:" + title + ":" + row.getDirector();
                    // ③ 组装成一段可读文本，作为图召回的文档内容
                    // 例如：《十面埋伏》的导演 张艺谋 还执导了：英雄 (2002)、影 (2016)
                    String content = "《" + title + "》的导演 " + row.getDirector()
                            + " 还执导了：" + String.join("、", otherMovies);
                    // putIfAbsent：同 id 已存在就不覆盖，实现去重
                    documents.putIfAbsent(id, new RankedDocument(id, content));
                    // 达到 topK 就提前结束内层循环
                    if (documents.size() >= topK) {
                        break;
                    }
                }
                // 达到 topK 就提前结束外层循环
                if (documents.size() >= topK) {
                    break;
                }
            }

            List<RankedDocument> result = new ArrayList<>(documents.values());
            log.info("图召回完成，query={}，命中电影 {} 部，返回 {} 条", query, titles.size(), result.size());
            return result;
        } catch (Exception e) {
            // 图查询失败（连不上、认证错、Cypher 错等）：记录退避时间点，返回空让上层降级
            unavailableUntil = System.currentTimeMillis() + failureBackoffMs;
            log.warn("图召回失败，{} ms 内跳过图检索：{}", failureBackoffMs, e.getMessage());
            return List.of();
        }
    }
}
