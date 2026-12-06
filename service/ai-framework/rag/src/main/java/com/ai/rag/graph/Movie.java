package com.ai.rag.graph;

import org.springframework.data.neo4j.core.schema.Id;
import org.springframework.data.neo4j.core.schema.Node;

/**
 * 知识图谱中的「电影」节点实体。
 *
 * <p>这个 Java 类和 Neo4j 图里的节点是一一对应的：</p>
 * <ul>
 *     <li>{@code @Node("Movie")} —— 把这个类映射到图中标签为 {@code Movie} 的节点。
 *         也就是说 {@code neo4jTemplate.save(new Movie("十面埋伏", 2004))} 会在图里创建一个
 *         {@code (十面埋伏:Movie {title:"十面埋伏", year:2004})} 节点。</li>
 *     <li>{@code @Id} 标注的 {@code title} 字段是节点的业务主键。
 *         Neo4j 没有自增主键概念，通常用一个有业务意义的属性当 @Id。
 *         save 时会按 title 判断「这个节点存不存在」：存在就更新，不存在就新建，所以重复 save 同一名电影不会产生重复节点。</li>
 *     <li>{@code year} 是普通属性，会存成节点的属性，查询时可直接读。</li>
 * </ul>
 *
 * <p>注意：这个实体里没有定义 {@code @Relationship} 字段，所以它只描述「节点本身」，
 * 不描述「和导演的关系」。关系的建立由 {@code RagGraphController#link} 用手写 Cypher 完成，
 * 这样实体类能保持纯粹，不被图的拓扑结构耦合。</p>
 */
@Node("Movie")
public class Movie {

    /** 电影标题，同时作为节点的业务主键（@Id）。 */
    @Id
    private String title;

    /** 上映年份，节点属性。 */
    private int year;

    public Movie() {
    }

    public Movie(String title, int year) {
        this.title = title;
        this.year = year;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public int getYear() {
        return year;
    }

    public void setYear(int year) {
        this.year = year;
    }
}
