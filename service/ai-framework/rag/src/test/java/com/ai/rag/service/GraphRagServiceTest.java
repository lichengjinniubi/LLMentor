package com.ai.rag.service;

import com.ai.rag.graph.DirectorMoviesDto;
import com.ai.rag.graph.MovieGraphRepository;
import com.ai.rag.service.RrfFusion.RankedDocument;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class GraphRagServiceTest {

    private MovieGraphRepository repository;

    @BeforeEach
    void setUp() {
        repository = mock(MovieGraphRepository.class);
    }

    @Test
    void shouldReturnEmptyWhenDisabled() {
        GraphRagService service = new GraphRagService(false, 10, 30_000, repository);

        assertTrue(service.retrieve("十面埋伏的导演还执导过哪些电影？").isEmpty());
        verify(repository, never()).findTitlesMentionedIn(anyString());
    }

    @Test
    void shouldReturnEmptyForBlankQuery() {
        GraphRagService service = new GraphRagService(true, 10, 30_000, repository);

        assertTrue(service.retrieve("   ", 10).isEmpty());
        verify(repository, never()).findTitlesMentionedIn(anyString());
    }

    @Test
    void shouldRetrieveOtherMoviesBySameDirector() {
        when(repository.findTitlesMentionedIn(anyString())).thenReturn(List.of("十面埋伏"));
        when(repository.findOtherMoviesBySameDirector("十面埋伏")).thenReturn(List.of(
                new DirectorMoviesDto("张艺谋", List.of("影 (2016)", "英雄 (2002)"))));

        GraphRagService service = new GraphRagService(true, 10, 30_000, repository);

        List<RankedDocument> documents = service.retrieve("十面埋伏的导演还执导过哪些电影？", 10);

        assertEquals(1, documents.size());
        assertEquals("graph:十面埋伏:张艺谋", documents.get(0).id());
        assertTrue(documents.get(0).content().contains("张艺谋"));
        assertTrue(documents.get(0).content().contains("影 (2016)"));
    }

    @Test
    void shouldLimitResultsByTopK() {
        when(repository.findTitlesMentionedIn(anyString())).thenReturn(List.of("十面埋伏", "英雄"));
        when(repository.findOtherMoviesBySameDirector(anyString())).thenReturn(List.of(
                new DirectorMoviesDto("张艺谋", List.of("影 (2016)"))));

        GraphRagService service = new GraphRagService(true, 10, 30_000, repository);

        assertEquals(1, service.retrieve("张艺谋的电影", 1).size());
    }

    @Test
    void shouldDegradeAndBackOffWhenRepositoryFails() {
        when(repository.findTitlesMentionedIn(anyString()))
                .thenThrow(new RuntimeException("neo4j unavailable"));

        GraphRagService service = new GraphRagService(true, 10, 60_000, repository);

        assertTrue(service.retrieve("十面埋伏").isEmpty());
        // 第一次失败后进入退避期，第二次不应再访问图库
        assertTrue(service.retrieve("十面埋伏").isEmpty());
        verify(repository, times(1)).findTitlesMentionedIn(anyString());
    }
}
