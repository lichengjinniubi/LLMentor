package com.ai.rag.graph;

import org.springframework.data.neo4j.core.schema.Id;
import org.springframework.data.neo4j.core.schema.Node;

/**
 * 知识图谱中的「导演」节点实体。
 *
 * <p>和 {@link Movie} 同理：</p>
 * <ul>
 *     <li>{@code @Node("Director")} 映射到图中标签为 {@code Director} 的节点；</li>
 *     <li>{@code @Id} 标注的 {@code name} 是业务主键，save 同名导演不会产生重复节点。</li>
 * </ul>
 *
 * <p>图中的关系方向：{@code (d:Director) -[:DIRECTED]-> (m:Movie)}，即「导演执导了电影」。
 * 这个关系不在实体里定义，由 {@code RagGraphController#link} 用 Cypher 建立。</p>
 */
@Node("Director")
public class Director {

    /** 导演姓名，同时作为节点的业务主键（@Id）。 */
    @Id
    private String name;

    public Director() {
    }

    public Director(String name) {
        this.name = name;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }
}
