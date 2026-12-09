package com.ai.langchain4j.controller;

import com.ai.langchain4j.service.ModularRagService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * LangChain4j 模块化 RAG 调试接口。
 * 服务端口 8022，前缀 /rag。每个端点对应 ModularRagService 里的一条流水线，
 * 方便逐个观察 langchain4j 各组件（Transformer / Router / Aggregator / Injector）的效果。
 */
@RestController
@RequestMapping("/rag")
public class ModularRagController {

    @Autowired
    private ModularRagService modularRagService;

    /**
     * 入库：把文本片段向量化后存入向量库。RAG 的前提，先调它再问答。
     * 请求体是字符串数组，例如 ["刘备字玄德", "张飞字翼德"]。
     */
    @PostMapping("/ingest")
    public String ingest(@RequestBody List<String> texts) {
        int n = modularRagService.ingest(texts);
        return "已入库 " + n + " 条文本片段";
    }

    /** 最简 RAG：仅向量检索。 */
    @GetMapping("/basic")
    public String basic(@RequestParam String query) {
        return modularRagService.chatBasic(query);
    }

    /** 检索前问题改写：压缩（富化）+ 扩展。 */
    @GetMapping("/transform")
    public String transform(@RequestParam String query) {
        return modularRagService.chatWithTransform(query);
    }

    /** 规则路由：含「最新/今天/现在/当前」走 Web 搜索，否则走向量库。 */
    @GetMapping("/router-hybrid")
    public String routerHybrid(@RequestParam String query) {
        return modularRagService.chatWithHybridRouter(query);
    }

    /** 大模型智能路由：让 LLM 判断该用哪个检索器。 */
    @GetMapping("/router-llm")
    public String routerLlm(@RequestParam String query) {
        return modularRagService.chatWithLlmRouter(query);
    }

    /** 多路召回 + RRF 融合（ContentAggregator）。 */
    @GetMapping("/aggregator")
    public String aggregator(@RequestParam String query) {
        return modularRagService.chatWithAggregator(query);
    }

    /** 全流程：改写 + 路由 + 融合 + 自定义提示词注入。 */
    @GetMapping("/full")
    public String full(@RequestParam String query) {
        return modularRagService.chatFull(query);
    }
}
