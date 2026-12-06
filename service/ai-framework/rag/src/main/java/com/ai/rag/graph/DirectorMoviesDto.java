package com.ai.rag.graph;

import java.util.List;

/**
 * 「同一导演的其他电影」查询结果 DTO（Data Transfer Object）。
 *
 * <p>这不是图里的节点，而是 {@link MovieGraphRepository#findOtherMoviesBySameDirector}
 * 那条 Cypher 查询的返回结果投影。Spring Data Neo4j 会把 Cypher {@code RETURN} 子句里
 * 用 {@code AS} 起的别名，自动映射到这个类同名的字段上：</p>
 * <ul>
 *     <li>{@code RETURN d.name AS director} → 映射到字段 {@code director}；</li>
 *     <li>{@code RETURN collect(...) AS otherMovies} → 映射到字段 {@code otherMovies}。</li>
 * </ul>
 *
 * <p>字段名必须和 Cypher 里 {@code AS} 后的别名完全一致（不区分大小写也行，但建议一致），
 * 否则映射不上、字段会是 null。</p>
 */
public class DirectorMoviesDto {

    /** 导演姓名，对应 Cypher 里的 {@code d.name AS director}。 */
    private String director;

    /** 该导演执导的其他电影列表，每项形如「英雄 (2002)」，对应 Cypher 里的 {@code collect(...) AS otherMovies}。 */
    private List<String> otherMovies;

    public DirectorMoviesDto() {
    }

    public DirectorMoviesDto(String director, List<String> otherMovies) {
        this.director = director;
        this.otherMovies = otherMovies;
    }

    public String getDirector() {
        return director;
    }

    public void setDirector(String director) {
        this.director = director;
    }

    public List<String> getOtherMovies() {
        return otherMovies;
    }

    public void setOtherMovies(List<String> otherMovies) {
        this.otherMovies = otherMovies;
    }
}
