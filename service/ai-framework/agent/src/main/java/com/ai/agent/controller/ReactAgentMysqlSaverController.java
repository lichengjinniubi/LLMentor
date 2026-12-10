package com.ai.agent.controller;

import javax.sql.DataSource;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.alibaba.cloud.ai.graph.RunnableConfig;
import com.alibaba.cloud.ai.graph.agent.ReactAgent;
import com.alibaba.cloud.ai.graph.checkpoint.savers.mysql.MysqlSaver;
import com.alibaba.cloud.ai.graph.exception.GraphRunnerException;

/**
 * 基于 MysqlSaver 的 ReAct Agent 持久化（长期）记忆。
 *
 * <p>与 {@link ReactAgentController} 里 {@code MemorySaver} 的本质区别：
 * <ul>
 *   <li>MemorySaver —— 记忆存在 JVM 内存里，应用重启即丢失，只算「会话级短记忆」；</li>
 *   <li>MysqlSaver —— 每次 checkpoint 读写都落在 MySQL，应用重启后凭 threadId 仍能恢复
 *       全部历史消息，是真正的「长期记忆」。底层表结构由 MysqlSaver 自动维护：
 *       graph_thread 存线程（会话）元信息，graph_checkpoint 存每个会话的对话快照。</li>
 * </ul>
 *
 * <p>MysqlSaver 位于 graph-core（spring-ai-alibaba-agent-framework 传递引入），
 * 其 Builder 默认 CreateOption=CREATE_IF_NOT_EXISTS，首次使用时会自动建上述两张表，
 * 无需手工执行任何 DDL；数据库本身由 JDBC URL 的 createDatabaseIfNotExist=true 自动创建。
 *
 * <p>方法命名沿用「实现载体 + 实现方式（+ 是否流式）」规则：ReactAgent + MysqlSaver、非流式。
 */
@RestController
@RequestMapping("/agent")
public class ReactAgentMysqlSaverController {

    @Autowired
    private DataSource dataSource;

    @Autowired
    private ChatModel chatModel;

    /**
     * 带长期记忆的 ReAct Agent 对话（非流式）。
     *
     * <p>用法：同一个 chatId 多次调用即多轮对话；换一个 chatId 则是全新会话。
     * 应用重启后用原 chatId 继续对话，Agent 依然记得之前说过的话（记忆从 MySQL 恢复）。
     *
     * @param message 本次用户输入，例如「我叫 Hollis」/「我叫什么名字？」
     * @param chatId  会话标识，作为 RunnableConfig.threadId 传给 ReactAgent，
     *                MysqlSaver 按它隔离和恢复不同会话的 checkpoint
     */
    @GetMapping("/react-agent-mysql-saver")
    public String reactAgentMysqlSaver(@RequestParam String message, @RequestParam String chatId)
            throws GraphRunnerException {
        // 关键节点①：构建 ReactAgent，saver 换成 MysqlSaver
        //   - model：复用注入的 ChatModel（硅基流动 OpenAI 兼容装配，默认免费模型 Qwen/Qwen2.5-7B-Instruct）
        //   - saver：MysqlSaver 持有 DataSource，checkpoint 读写直接落 MySQL；
        //     Builder 默认 CREATE_IF_NOT_EXISTS，首次访问自动建 graph_checkpoint / graph_thread
        //   - 不注册工具：本端点专注验证「记忆」本身，问题由调用方通过 message 自由输入
        ReactAgent agent = ReactAgent.builder()
                .name("memoryAgent")
                .model(chatModel)
                .systemPrompt("你是一个乐于助人的智能助手，请简洁准确地回答。")
                .saver(new MysqlSaver.Builder()
                        .dataSource(dataSource)
                        .build())
                .build();

        // 关键节点②：threadId 即会话标识。call 之前框架会先按 threadId 从 MySQL 加载该会话
        // 的历史 checkpoint（恢复记忆），call 结束后把本轮对话作为新 checkpoint 写回 MySQL
        RunnableConfig config = RunnableConfig.builder()
                .threadId(chatId)
                .build();

        // 关键节点③：一次 call 完成对话；记忆的保存/恢复全部由 saver 透明处理
        AssistantMessage response = agent.call(message, config);

        return response.getText();
    }

}
