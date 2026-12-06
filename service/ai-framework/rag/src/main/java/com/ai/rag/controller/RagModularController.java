package com.ai.rag.controller;

import com.ai.rag.service.ModularRagService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;

/**
 * Spring AI 模块化 RAG（Modular RAG）调试接口。
 *
 * <p>每个接口对应 RetrievalAugmentationAdvisor 的一种组件组合，方便逐个验证效果：</p>
 * <ul>
 *     <li>{@code /basic}       —— 仅 DocumentRetriever（最简 RAG）</li>
 *     <li>{@code /filter}      —— 运行时传入元数据过滤表达式</li>
 *     <li>{@code /compression} —— CompressionQueryTransformer（多轮压缩，需带历史）</li>
 *     <li>{@code /rewrite}     —— RewriteQueryTransformer（关键词改写）</li>
 *     <li>{@code /translation} —— TranslationQueryTransformer（翻译后检索）</li>
 *     <li>{@code /expansion}   —— MultiQueryExpander（查询扩展 + 合并）</li>
 *     <li>{@code /full}        —— 全流程：扩展 → 检索 → 合并 → 提示增强 → 生成</li>
 * </ul>
 */
@Slf4j
@RestController
@RequestMapping("/rag/modular")
public class RagModularController {

    private final ModularRagService modularRagService;

    public RagModularController(ModularRagService modularRagService) {
        this.modularRagService = modularRagService;
    }

    /** 基础 RAG：只做向量检索 + 生成。 */
    @GetMapping("/basic")
    public String basic(@RequestParam("query") String query) {
        return modularRagService.chatBasic(query);
    }

    /** 带元数据过滤：只在指定 fileName 的文档里检索。 */
    @GetMapping("/filter")
    public String filter(@RequestParam("query") String query,
                         @RequestParam("fileName") String fileName) {
        return modularRagService.chatWithFilter(query, fileName);
    }

    /**
     * 多轮压缩：把历史对话和当前问题压缩成一个独立查询再检索。
     * 不传 prevUser/prevAssistant 时，使用内置的《三国演义》演示历史。
     */
    @GetMapping("/compression")
    public String compression(@RequestParam("query") String query,
                              @RequestParam(value = "prevUser", required = false) String prevUser,
                              @RequestParam(value = "prevAssistant", required = false) String prevAssistant) {
        List<Message> history = buildHistory(prevUser, prevAssistant);
        log.info("compression 演示，history 条数={}，query={}", history.size(), query);
        return modularRagService.chatWithCompression(query, history);
    }

    /** 关键词改写：把问题改写成更利于检索的问法。 */
    @GetMapping("/rewrite")
    public String rewrite(@RequestParam("query") String query) {
        return modularRagService.chatWithRewrite(query);
    }

    /**
     * 翻译检索：把问题翻译成 targetLanguage 再检索。
     * 文档库是中文时，用英文提问并传 targetLanguage=zh 演示效果。
     */
    @GetMapping("/translation")
    public String translation(@RequestParam("query") String query,
                              @RequestParam(value = "targetLanguage", defaultValue = "zh") String targetLanguage) {
        return modularRagService.chatWithTranslation(query, targetLanguage);
    }

    /** 查询扩展：一个问题扩展成 3 个，多路检索后合并去重。 */
    @GetMapping("/expansion")
    public String expansion(@RequestParam("query") String query) {
        return modularRagService.chatWithExpansion(query);
    }

    /** 全流程：扩展 → 检索 → 合并 → 提示增强 → 生成。 */
    @GetMapping("/full")
    public String full(@RequestParam("query") String query) {
        return modularRagService.chatFullPipeline(query);
    }

    /**
     * 组装历史消息：都传了就用传入的，否则用内置演示历史。
     */
    private List<Message> buildHistory(String prevUser, String prevAssistant) {
        if (prevUser != null && !prevUser.isBlank()
                && prevAssistant != null && !prevAssistant.isBlank()) {
            List<Message> history = new ArrayList<>();
            history.add(new UserMessage(prevUser));
            history.add(new AssistantMessage(prevAssistant));
            return history;
        }
        return modularRagService.demoHistory();
    }
}
