package com.ai.rag.controller;

import com.ai.rag.graph.Director;
import com.ai.rag.graph.Movie;
import com.ai.rag.service.GraphRagService;
import com.ai.rag.service.RrfFusion.RankedDocument;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.data.neo4j.core.Neo4jTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * Graph RAG：图召回调试接口与示例数据初始化。
 *
 * <p>这个 Controller 干两件事：
 * <ol>
 *     <li>{@code POST /rag/graph/init} —— 把设计文档里的示例电影图谱写进 Neo4j（数据加载）；</li>
 *     <li>{@code GET /rag/graph/query} —— 只跑图召回，方便和向量 / BM25 两路单独对比。</li>
 * </ol>
 * </p>
 *
 * <p>注入的三个 Bean 分工：
 * <ul>
 *     <li>{@link GraphRagService} —— 图召回业务逻辑（实体定位 + 两跳遍历 + 结果组装）；</li>
 *     <li>{@link Neo4jTemplate} —— 高层 API，按实体对象 save 节点（带 upsert 语义）；</li>
 *     <li>{@link Neo4jClient} —— 底层 API，直接执行手写 Cypher，用来建立节点之间的关系。</li>
 * </ul>
 * </p>
 */
@RestController
@RequestMapping("/rag/graph")
public class RagGraphController {

    private final GraphRagService graphRagService;
    private final Neo4jTemplate neo4jTemplate;
    private final Neo4jClient neo4jClient;

    public RagGraphController(GraphRagService graphRagService,
                              Neo4jTemplate neo4jTemplate,
                              Neo4jClient neo4jClient) {
        this.graphRagService = graphRagService;
        this.neo4jTemplate = neo4jTemplate;
        this.neo4jClient = neo4jClient;
    }

    /**
     * 只做图召回，便于和向量 / BM25 两路对比。
     *
     * <p>返回里带上 {@code enabled} 标志，方便排查「为什么没召回」——
     * 如果 enabled=false，说明 {@code rag.graph.enabled} 没开，图检索根本没参与。</p>
     */
    @GetMapping("/query")
    public Map<String, Object> query(@RequestParam String query,
                                     @RequestParam(defaultValue = "10") int topK) {
        List<RankedDocument> documents = graphRagService.retrieve(query, topK);
        return Map.of(
                "query", query,
                "enabled", graphRagService.isEnabled(),
                "documents", documents);
    }

    /**
     * 写入设计文档中的电影示例图谱，方便本地验证多跳查询。
     *
     * <p>数据加载分两步走，原因是 Spring Data Neo4j 的实体模型里 Movie 和 Director
     * 没有互相持有关系字段（为了保持实体简单），所以：
     * <ol>
     *     <li><b>先存节点</b>：用 {@code neo4jTemplate.save(...)} 把 Director、Movie 节点写进去；</li>
     *     <li><b>再连关系</b>：用 {@link #link(String, String)} 手写 Cypher，在节点之间建立 DIRECTED 关系。</li>
     * </ol>
     * </p>
     *
     * <p>关于 save 的幂等性：实体上标了 {@code @Id}（Director 是 name，Movie 是 title），
     * 所以对同一个 name/title 反复 save，Neo4j 不会创建重复节点，而是更新已有节点——
     * 相当于 SQL 里的 upsert（存在则更新，不存在则插入）。因此这个接口重复调用是安全的。</p>
     *
     * <p>写入完成后，图里会形成这样的结构：</p>
     * <pre>
     * (张艺谋:Director) -[:DIRECTED]-> (十面埋伏:Movie {year:2004})
     * (张艺谋:Director) -[:DIRECTED]-> (影:Movie {year:2016})
     * (张艺谋:Director) -[:DIRECTED]-> (英雄:Movie {year:2002})
     * (陈思诚:Director) -[:DIRECTED]-> (误杀:Movie {year:2019})
     * </pre>
     */
    @PostMapping("/init")
    public String initData() {
        // 图召回开关没开时拒绝写入，避免「写了但业务用不上」的混淆
        if (!graphRagService.isEnabled()) {
            return "图检索未启用，请先设置 rag.graph.enabled=true";
        }
        try {
            // ---- 第一步：存节点 ----
            // save 一个 Director("张艺谋") → 在图里创建/更新 (张艺谋:Director {name:"张艺谋"})
            neo4jTemplate.save(new Director("张艺谋"));
            neo4jTemplate.save(new Director("陈思诚"));

            // save 一个 Movie("十面埋伏", 2004) → 创建/更新 (十面埋伏:Movie {title:"十面埋伏", year:2004})
            neo4jTemplate.save(new Movie("十面埋伏", 2004));
            neo4jTemplate.save(new Movie("影", 2016));
            neo4jTemplate.save(new Movie("英雄", 2002));
            neo4jTemplate.save(new Movie("误杀", 2019));

            // ---- 第二步：连关系 ----
            // 把上面存好的节点用 DIRECTED 关系连起来（导演 → 执导 → 电影）
            link("张艺谋", "十面埋伏");
            link("张艺谋", "影");
            link("张艺谋", "英雄");
            link("陈思诚", "误杀");

            return "图数据初始化完成";
        } catch (Exception e) {
            // 图库连接失败、认证错误等都会走到这里，返回给调用方排查
            return "图数据初始化失败：" + e.getMessage();
        }
    }

    /**
     * 在「导演」和「电影」两个已存在的节点之间建立 DIRECTED 关系（幂等）。
     *
     * <p>为什么不用 {@code neo4jTemplate.save} 连关系？因为 Movie / Director 实体里没有定义
     * 关系字段（没有 {@code @Relationship}），save 只会写节点本身，不会写关系。
     * 关系的建立需要直接执行 Cypher，所以这里用底层的 {@link Neo4jClient}。</p>
     *
     * <p>Cypher 逐句拆解：
     * <pre>
     * MATCH (d:Director {name: $name}), (m:Movie {title: $title})
     *   -- 先找到两个已存在的节点：name 匹配的导演 d、title 匹配的电影 m
     *   -- 用 MATCH 而不是 CREATE，是为了只在节点确实存在时才连关系，避免凭空造出孤立节点
     * MERGE (d)-[:DIRECTED]->(m)
     *   -- MERGE = 存在则匹配、不存在则创建。这里对关系做幂等：
     *   -- 如果 d 和 m 之间已经有 DIRECTED 关系，就什么都不做；没有就新建一条。
     *   -- 这样接口重复调用不会产生重复的关系边。
     * </pre>
     * </p>
     *
     * <p>参数绑定：{@code .bind(director).to("name")} 把 Java 变量 director 的值绑到
     * Cypher 里的 {@code $name} 参数，{@code .bind(title).to("title")} 同理。
     * 用参数化绑定而不是字符串拼接，能防止 Cypher 注入（类比 SQL 的 PreparedStatement）。</p>
     *
     * @param director 导演姓名，必须是已存在的 Director 节点的 name
     * @param title    电影标题，必须是已存在的 Movie 节点的 title
     */
    private void link(String director, String title) {
        neo4jClient.query("""
                        MATCH (d:Director {name: $name}), (m:Movie {title: $title})
                        MERGE (d)-[:DIRECTED]->(m)
                        """)
                .bind(director).to("name")
                .bind(title).to("title")
                .run();
    }
}
