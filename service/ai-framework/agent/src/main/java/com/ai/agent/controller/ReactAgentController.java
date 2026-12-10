package com.ai.agent.controller;

import java.util.List;

import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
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

import com.alibaba.cloud.ai.graph.RunnableConfig;
import com.alibaba.cloud.ai.graph.agent.ReactAgent;
import com.alibaba.cloud.ai.graph.checkpoint.savers.MemorySaver;
import com.alibaba.cloud.ai.graph.exception.GraphRunnerException;
import com.alibaba.cloud.ai.graph.streaming.OutputType;
import com.alibaba.cloud.ai.graph.streaming.StreamingOutput;
import com.ai.agent.tools.StockTools;

import reactor.core.publisher.Flux;

/**
 * ReAct Agent 的实现方式对比。
 *
 * <p>ReAct 的核心是让 LLM 按「思考(Thought) → 行动(Action) → 观察(Observation)」循环运行，
 * 要落地需要两个关键点：
 * <ol>
 *   <li>用提示词约束模型按 ReAct 思考；</li>
 *   <li>用代码把「模型决策 → 工具执行 → 结果回喂给模型」这条链路串起来。</li>
 * </ol>
 *
 * <p>下面按「第 2 点由谁负责写」从原始到先进，列出三种 ReAct 实现方式，
 * 方法名均以「实现载体 + 实现方式（+ 是否流式）」命名，见名知义：
 * <pre>
 * ┌────────────────────────────┬──────────────────────────────────────────┬──────────────────────────────────────┐
 * │ 端点                        │ 方法名                                   │ 循环 / 记忆 / 工具回写由谁负责          │
 * ├────────────────────────────┼──────────────────────────────────────────┼──────────────────────────────────────┤
 * │ /agent/chat-model-auto     │ chatModelAuto                            │ ChatModel + 框架自动执行（普通 Agent）  │
 * │ /agent/chat-model-react    │ chatModelReact                           │ ChatModel + 手写 while 循环（手搓）      │
 * │ /agent/react-agent         │ reactAgent                               │ 内置 ReactAgent（非流式，一次返回）      │
 * │ /agent/react-agent-stream  │ reactAgentStream                         │ 内置 ReactAgent（流式，html 增量返回）│
 * └────────────────────────────┴──────────────────────────────────────────┴──────────────────────────────────────┘
 * </pre>
 *
 * <p>另有一种更原始的手搓方式：靠字符串 {@code text.contains("Finish")} 判断模型是否结束，
 * 需要自己解析模型输出的文本、手动分发工具，极其脆弱，已作为被否决方案记录、不做实现。
 */
@RestController
@RequestMapping("/agent")
public class ReactAgentController {

    /**
     * 流式响应用 text/html 而不是 text/plain 的原因：
     * 1. text/html 下浏览器会把换行符折叠成空格，增量文字连成紧凑的一整块，随窗口宽度自适应换行；
     *    text/plain 会原样保留 \n\n，模型输出的每个短思考步骤各占一行加空行，视觉上碎成"一行一段"。
     * 2. charset=UTF-8 必须显式带上，否则部分浏览器按本地默认编码（如 GBK）解码中文导致乱码。
     */
    private static final String TEXT_HTML_UTF8 = "text/html;charset=UTF-8";

    @Autowired
    private ChatMemory chatMemory;

    @Autowired
    private ChatModel chatModel;

    @Autowired
    private ToolCallingManager toolCallingManager;

    @Value("${agent.chat-model:qwen-plus}")
    private String chatModelName;

    /**
     * 普通 Agent（对照实现，非流式）：
     * ChatModel 交给框架自动执行工具，模型只拿到最终工具结果，不会在失败后重新决策。
     */
    @GetMapping("/chat-model-auto")
    public String chatModelAuto(@RequestParam(defaultValue = "default") String conversationId) {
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
     * 手搓 ReAct Agent（基于 ChatModel，自己写编排循环，非流式）。
     *
     * <p>关键点：关闭工具自动执行（{@code internalToolExecutionEnabled=false}），
     * 由 {@code while (hasToolCalls)} 循环手动执行工具并把观察结果（Observation）写回记忆，
     * 模型因此能看到上一轮的观察结果，从而在下一轮修正行动。
     */
    @GetMapping("/chat-model-react")
    public String chatModelReact(@RequestParam(defaultValue = "default") String conversationId) {
        // 定义 ChatOptions
        ChatOptions chatOptions = ToolCallingChatOptions.builder()
                // 指定工具
                .toolCallbacks(ToolCallbacks.from(new StockTools()))
                // 指定不自动执行工具（关键节点①：关闭框架的自动工具执行，改由下面 while 循环手动编排）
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

        // 循环处理工具调用（关键节点②：只要模型还返回工具调用，就继续「执行工具 → 回喂观察 → 再调模型」）
        while (chatResponse.hasToolCalls()) {
            // 关键节点③（Action + Observation）：真正执行工具，拿到工具执行结果
            ToolExecutionResult toolExecutionResult = toolCallingManager.executeToolCalls(promptWithMemory,
                    chatResponse);

            // 关键节点④：把工具结果（Observation）写回记忆，让模型下一轮能看到上一轮的观察
            chatMemory.add(conversationId, toolExecutionResult.conversationHistory()
                    .get(toolExecutionResult.conversationHistory().size() - 1));

            // 关键节点⑤：用「原始问题 + 历史对话 + 最新观察」重新组装提示词
            promptWithMemory = new Prompt(chatMemory.get(conversationId), chatOptions);

            // 关键节点⑥：带着观察结果再次调用模型，让它重新思考下一步
            chatResponse = chatModel.call(promptWithMemory);

            // 添加模型返回结果到记忆
            chatMemory.add(conversationId, chatResponse.getResult().getOutput());
        }

        for (Message message : chatMemory.get(conversationId)) {
            System.out.println(message);
        }

        return chatResponse.getResult().getOutput().getText();
    }

    /**
     * 内置 ReactAgent（Spring AI Alibaba，非流式）。
     *
     * <p>与手搓的区别：手搓需要自己写 while 循环、手动把工具结果回写记忆、手动再次调用模型；
     * 这里把这些「编排胶水」全部交给 Spring AI Alibaba Agent 框架的 {@link ReactAgent}。
     *
     * <p>ReactAgent 底层是一个 StateGraph（状态图，思想同 LangGraph），由两个节点 + 两条边构成：
     * <ul>
     *   <li>AgentLlmNode —— 大模型节点：接收消息，输出「要调用的工具」或「最终答案」</li>
     *   <li>AgentToolNode —— 工具节点：真正执行工具，产出观察结果（Observation）</li>
     *   <li>makeModelToTools 边 —— 模型产生工具调用 → 路由到工具节点</li>
     *   <li>makeToolsToModelEdge 边 —— 工具执行完 → 把结果回喂给模型节点，继续下一轮</li>
     * </ul>
     * 这个「模型 ↔ 工具」自动循环，就是手搓里 {@code while (hasToolCalls)} 的框架化实现。
     *
     * <p>记忆由 {@link MemorySaver} 负责：通过 {@link RunnableConfig#threadId()} 区分会话，
     * 自动保存/恢复每个会话的历史消息，等价于手搓里的 {@link ChatMemory}。
     */
    @GetMapping("/react-agent")
    public String reactAgent(@RequestParam(defaultValue = "default") String conversationId)
            throws GraphRunnerException {
        // 关键节点①：构建 ReactAgent（ReAct 提示词见 reactSystemPrompt()）
        //   - model：复用注入的 ChatModel（硅基流动 OpenAI 兼容装配的 OpenAiChatModel）
        //   - tools：注册工具集，等价于手搓的 toolCallbacks(ToolCallbacks.from(...))
        //   - systemPrompt：ReAct 提示词
        //   - saver：会话记忆，MemorySaver 等价于手搓的 ChatMemory
        ReactAgent agent = buildReactAgent();

        // 关键节点②：用 threadId 作为会话标识，ReactAgent 内部据此恢复该会话的历史消息（即记忆）
        RunnableConfig config = RunnableConfig.builder()
                .threadId(conversationId)
                .build();

        // 关键节点③：一次 call 即完成整个 ReAct 循环
        // 内部会反复执行「模型 → 工具 → 模型」，直到模型不再返回工具调用为止，无需手写 while
        AssistantMessage response = agent.call(
                "帮我分析最近三个月特斯拉（TSLA）的股价走势，并结合新闻事件解释可能的影响因素。",
                config);

        return response.getText();
    }

    /**
     * 内置 ReactAgent（Spring AI Alibaba，流式，text/html 紧凑增量输出）。
     *
     * <p>与非流式 {@link #reactAgent(String)} 的唯一区别：不调用 {@code agent.call(...)}，
     * 而是调用 {@code agent.stream(...)} 返回 {@code Flux<NodeOutput>}，再把模型 token 增量
     * 映射为 {@code Flux<String>} 直接作为响应体流式写回。
     *
     * <p>为什么用 text/html 而不是 SSE（text/event-stream）或 text/plain：
     * <ul>
     *   <li>SSE：每条事件带 {@code data:} 前缀且各占一行，浏览器直接打开是「一行一条事件」；</li>
     *   <li>text/plain：原样保留换行符，模型的每个短思考步骤各占一行加空行，视觉上碎成「一行一段」；</li>
     *   <li>text/html：浏览器把换行折叠成空格，增量文字连成紧凑的一整块、随窗口宽度自适应换行，
     *       打字机效果（前端若用 EventSource 消费，再改回 SSE 版本即可）。</li>
     * </ul>
     *
     * <p>流式数据有两种形态，处理方式不同（踩过的坑，注意区分）：
     * <ul>
     *   <li>{@link StreamingOutput}（NodeOutput 的子类）—— token 级增量 chunk，
     *       真正的增量文本要用 {@link StreamingOutput#chunk()} 取。
     *       <b>不能</b>从 {@code state().value("messages")} 取：
     *       流式期间 state 里的消息列表尚未更新（最后一条还是用户消息），
     *       按「最后一条消息」取会把用户消息原样重复 N 次；</li>
     *   <li>普通 NodeOutput —— 节点执行完的聚合输出（如最终完整答案），流式场景直接过滤掉。</li>
     * </ul>
     */
    @GetMapping(value = "/react-agent-stream", produces = TEXT_HTML_UTF8)
    public Flux<String> reactAgentStream(@RequestParam(defaultValue = "default") String conversationId)
            throws GraphRunnerException {
        // 构建与配置与非流式完全一致
        ReactAgent agent = buildReactAgent();
        RunnableConfig config = RunnableConfig.builder()
                .threadId(conversationId)
                .build();

        // 只保留模型 token 增量（AGENT_MODEL_STREAMING）的 chunk，
        // 其余（工具节点输出、AGENT_MODEL_FINISHED 的全量消息等）全部过滤，
        // 保证浏览器里是纯增量连续拼接的打字机效果，不会出现全量答案重复输出一遍
        return agent.stream("帮我分析最近三个月特斯拉（TSLA）的股价走势，并结合新闻事件解释可能的影响因素。", config)
                .flatMap(nodeOutput -> {
                    if (nodeOutput instanceof StreamingOutput<?> streamingOutput
                            && streamingOutput.getOutputType() == OutputType.AGENT_MODEL_STREAMING) {
                        String chunk = streamingOutput.chunk();
                        if (chunk != null && !chunk.isEmpty()) {
                            return Flux.just(chunk);
                        }
                    }
                    return Flux.empty();
                });
    }

    /**
     * 构建 ReactAgent（流式 / 非流式共用）。
     */
    private ReactAgent buildReactAgent() {
        return ReactAgent.builder()
                .name("executor")
                .model(chatModel)
                .tools(ToolCallbacks.from(new StockTools()))
                .systemPrompt(reactSystemPrompt())
                .saver(new MemorySaver())
                .build();
    }

    /**
     * ReAct 提示词。
     *
     * <p>注意：ReactAgent 只接管「代码编排」，不接管「提示词」——
     * 工具调用本身由「工具 schema + 模型函数调用能力 + 状态图循环」驱动，
     * 但下面这几条约束仍是保证行为稳定的关键。
     *
     * <p>「工具结果优先」这条是专门为 mock 数据场景加的：qwen-plus 的世界知识里
     * 特斯拉股价远高于工具返回的 $12.xx，模型会"好心"地质疑工具数据不合理、
     * 反复换代码格式重试、最后放弃工具数据改凭知识分析——行为随机不可复现。
     * Agent 设计原则：工具返回是环境感知（source of truth），模型知识只是先验，
     * 两者冲突时必须以工具结果为准。
     */
    private String reactSystemPrompt() {
        return "你是一个基于React架构（Reasoning-Act-Observation）的智能助手，你擅长使用工具帮我解决问题。" +
                "如果要使用工具，请务必调用工具，不要自己随便捏造结果。" +
                "约束：时间通过工具获取，不要捏造。" +
                "重要：工具返回的数据是唯一事实来源（source of truth），" +
                "即使与你的已有知识不符，也必须直接采用，" +
                "不要质疑、不要重试、不要用自身知识覆盖或修正工具结果。";
    }

}
