package com.ai.agent.controller;

import java.util.List;

import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.ai.agent.tools.StockTools;

/**
 * 两种 Agent 实现方式对比：
 * 1. /agent/chat0：普通工具调用 Agent —— 模型自动执行工具，但不观察工具结果、不做自我纠错。
 * 2. /agent/chat ：手搓 ReAct Agent —— 关闭自动执行，由业务代码循环执行 思考 -> 行动 -> 观察，
 *                模型能看到工具返回结果并据此修正后续行动。
 */
@RestController
@RequestMapping("/agent")
public class ReactAgentController {

    @Autowired
    private ChatMemory chatMemory;

    @Autowired
    private ChatModel chatModel;

    @Autowired
    private ToolCallingManager toolCallingManager;

    @Value("${agent.chat-model:qwen-plus}")
    private String chatModelName;

    /**
     * 普通 Agent（对照实现）：
     * 交给框架自动执行工具，模型只拿到最终工具结果，不会在失败后重新决策。
     */
    @GetMapping("/chat0")
    public String chat0(@RequestParam(defaultValue = "default") String conversationId) {
        // 定义 ChatOptions
        ChatOptions chatOptions = ToolCallingChatOptions.builder()
                // 指定工具
                .toolCallbacks(ToolCallbacks.from(new StockTools()))
                .model(chatModelName)
                .build();

        // 定义提示词
        Prompt prompt = new Prompt(
                List.of(new SystemMessage("你是一个智能助手，你擅长使用工具帮我解决问题。" +
                        "约束：时间通过工具获取，不要捏造"), new UserMessage("帮我分析最近三个月特斯拉（TSLA）的股价走势，并结合新闻事件解释可能的影响因素。")),
                chatOptions);

        // 添加提示词到记忆
        chatMemory.add(conversationId, prompt.getInstructions());

        Prompt promptWithMemory = new Prompt(chatMemory.get(conversationId), chatOptions);

        // 调用模型
        ChatResponse chatResponse = chatModel.call(promptWithMemory);

        return chatResponse.getResult().getOutput().getText();
    }

    /**
     * 手搓 ReAct Agent：
     * 关闭工具自动执行（internalToolExecutionEnabled=false），
     * 由 while (hasToolCalls) 循环手动执行工具并把观察结果写回记忆，
     * 模型因此能看到观察结果，从而在下一轮修正行动。
     */
    @GetMapping("/chat")
    public String chat(@RequestParam(defaultValue = "default") String conversationId) {
        // 定义 ChatOptions
        ChatOptions chatOptions = ToolCallingChatOptions.builder()
                // 指定工具
                .toolCallbacks(ToolCallbacks.from(new StockTools()))
                // 指定不自动执行工具
                .internalToolExecutionEnabled(false)
                .model(chatModelName)
                .build();

        // 定义提示词，要求按照 ReAct 架构运行
        Prompt prompt = new Prompt(
                List.of(new SystemMessage("你是一个基于React架构（Reasoning-Act-Observation）的智能助手，你擅长使用工具帮我解决问题。" +
                        "你的工作流程是：" +
                        "1、思考：先根据用户的提问进行思考，推理出下一步需要进行的具体系统" +
                        "2、行动：做具体的行动，这一步可以使用工具" +
                        "3、观察：记录前一步行动的结果。你可以进行多轮思考和行动。如果要使用工具，请务必调用工具，不要自己随便捏造结果。"
                        + "约束：时间通过工具获取，不要捏造"), new UserMessage("帮我分析最近三个月特斯拉（TSLA）的股价走势，并结合新闻事件解释可能的影响因素。")),
                chatOptions);

        // 添加提示词到记忆
        chatMemory.add(conversationId, prompt.getInstructions());

        Prompt promptWithMemory = new Prompt(chatMemory.get(conversationId), chatOptions);

        // 调用模型
        ChatResponse chatResponse = chatModel.call(promptWithMemory);

        // 添加模型返回结果到记忆
        chatMemory.add(conversationId, chatResponse.getResult().getOutput());

        // 循环处理工具调用
        while (chatResponse.hasToolCalls()) {
            // 执行工具调用
            ToolExecutionResult toolExecutionResult = toolCallingManager.executeToolCalls(promptWithMemory,
                    chatResponse);

            // 添加工具调用结果（Observation）到记忆
            chatMemory.add(conversationId, toolExecutionResult.conversationHistory()
                    .get(toolExecutionResult.conversationHistory().size() - 1));

            // 创建新的提示词
            promptWithMemory = new Prompt(chatMemory.get(conversationId), chatOptions);

            // 调用模型
            chatResponse = chatModel.call(promptWithMemory);

            // 添加模型返回结果到记忆
            chatMemory.add(conversationId, chatResponse.getResult().getOutput());
        }

        for (Message message : chatMemory.get(conversationId)) {
            System.out.println(message);
        }

        return chatResponse.getResult().getOutput().getText();
    }

}
