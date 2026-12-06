package com.ai.rag.graph;

import org.springframework.data.neo4j.repository.Neo4jRepository;
import org.springframework.data.neo4j.repository.query.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

/**
 * 电影知识图谱查询仓库。
 *
 * <p>继承 {@link Neo4jRepository} 后，Spring Data Neo4j 会自动为我们生成基础的 CRUD 能力
 * （save / findById / findAll / delete 等），无需手写实现类。这里只声明两个自定义查询，
 * 分别对应图召回的两步：①实体定位 ②两跳关系遍历。</p>
 *
 * <p>泛型参数 {@code <Movie, String>} 的含义：
 * <ul>
 *     <li>第一个参数 {@code Movie} —— 这个 Repository 操作的主节点实体类型；</li>
 *     <li>第二个参数 {@code String} —— 该实体 {@code @Id} 字段（即 title）的类型。</li>
 * </ul>
 * </p>
 */
public interface MovieGraphRepository extends Neo4jRepository<Movie, String> {

    /**
     * 第一步：实体定位（Entity Linking）。
     *
     * <p>自然语言问题不能直接拿去图上遍历，得先把它「锚定」到图里的某个种子节点。
     * 这里用最简单的字符串包含匹配：扫描所有电影节点，只要问题文本里出现了某部电影的标题，
     * 就认为这部电影被提到了，把它作为后续两跳查询的起点。</p>
     *
     * <p>Cypher 逐句拆解：
     * <pre>
     * MATCH (m:Movie)              -- 匹配图中所有标签为 Movie 的节点，绑定到变量 m
     * WHERE $query CONTAINS m.title  -- 过滤：传入的问题字符串 $query 里包含 m 的标题
     * RETURN m.title               -- 只返回命中的电影标题（字符串列表）
     * </pre>
     * 说明：
     * <ul>
     *     <li>{@code (m:Movie)} 是节点语法：圆括号里冒号前是变量名 m，冒号后是节点标签 Movie；</li>
     *     <li>{@code $query} 是参数占位符，由 Spring Data Neo4j 把方法参数 {@code query} 注入进去；</li>
     *     <li>{@code CONTAINS} 是 Cypher 的字符串包含运算符（区分大小写），类似 SQL 的 LIKE '%xxx%'。</li>
     * </ul>
     * </p>
     *
     * @param query 用户的自然语言问题，例如「电影《十面埋伏》的导演还执导过什么？」
     * @return 问题中提到的所有电影标题列表，例如 {@code ["十面埋伏"]}
     */
    @Query("""
            MATCH (m:Movie)
            WHERE $query CONTAINS m.title
            RETURN m.title
            """)
    List<String> findTitlesMentionedIn(@Param("query") String query);

    /**
     * 第二步：两跳关系遍历（Multi-hop Query）。
     *
     * <p>拿到种子电影后，沿图的拓扑走两跳：电影 →（被）导演 → 该导演的其他电影。
     * 这正是向量 / 关键词召回做不好的「多跳推理」——同一个事实分散在不同文本里，
     * 但在图上一跳就连通了。</p>
     *
     * <p>Cypher 逐句拆解：
     * <pre>
     * MATCH (m:Movie {title: $title}) <-[:DIRECTED]- (d:Director) -[:DIRECTED]-> (other:Movie)
     *   -- 一次性匹配一条长度为 2 的路径，三段含义：
     *   --   (m:Movie {title: $title})  : 标签为 Movie、title 等于入参的节点（种子电影）
     *   --   <-[:DIRECTED]- (d:Director) : 有一个标签为 Director 的节点 d，沿 DIRECTED 关系指向 m
     *   --                                注意箭头方向：<- 表示 d → m，即「d 执导了 m」
     *   --   -[:DIRECTED]-> (other:Movie): d 还沿 DIRECTED 关系指向另一部电影 other
     * WHERE other.title <> $title
     *   -- 排除种子电影自身：否则「十面埋伏」的导演的其他电影里会把「十面埋伏」也算进去
     * RETURN d.name AS director,
     *        collect(other.title + ' (' + other.year + ')') AS otherMovies
     *   -- 按导演分组（collect 会把同组的 other 聚合成列表），
     *   -- 并把标题和年份拼成「英雄 (2002)」这种可读字符串返回
     * </pre>
     * 说明：
     * <ul>
     *     <li>{@code (m:Movie {title: $title})} 花括号里是属性过滤，等价于 {@code WHERE m.title = $title}；</li>
     *     <li>{@code <-[:DIRECTED]-} 中括号里是关系类型 DIRECTED，箭头 {@code <-} / {@code ->} 表示方向；</li>
     *     <li>{@code AS director} 给返回列起别名，Spring Data Neo4j 会按别名把结果映射到
     *         {@link DirectorMoviesDto} 的同名字段（director / otherMovies）；</li>
     *     <li>{@code collect(...)} 是聚合函数，类似 SQL 的 GROUP_CONCAT，会按非聚合列（这里是 d.name）分组。</li>
     * </ul>
     * </p>
     *
     * @param title 第一步定位到的种子电影标题，例如 {@code "十面埋伏"}
     * @return 每个导演及其执导的其他电影列表，例如
     *         {@code [DirectorMoviesDto(director="张艺谋", otherMovies=["英雄 (2002)", "影 (2016)"])]}
     */
    @Query("""
            MATCH (m:Movie {title: $title}) <-[:DIRECTED]- (d:Director) -[:DIRECTED]-> (other:Movie)
            WHERE other.title <> $title
            RETURN d.name AS director, collect(other.title + ' (' + other.year + ')') AS otherMovies
            """)
    List<DirectorMoviesDto> findOtherMoviesBySameDirector(@Param("title") String title);
}
