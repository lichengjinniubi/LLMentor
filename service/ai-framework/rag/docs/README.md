# RAG 模块学习文档

本目录按「章节」组织，每个章节对应 RAG 链路中的一个能力点，记录五件事：

1. 这一章解决了什么问题；
2. 我实际使用的完整流程；
3. 代码为什么这样写（设计与取舍）；
4. 涉及哪些代码文件和参考资料；
5. 怎么启动、调用和验证。

## 章节索引

| 主题 | 状态 |
|---|---|
| [混合检索](./混合检索.md)（向量 + BM25 + RRF） | ✅ 已完成 |
| [重排序](./重排序.md)（qwen3-rerank 精排） | ✅ 已完成 |
| 文档读取与分片 | 待补充 |
| 向量化与 PgVector 入库 | 待补充 |
| 相似度检索与阈值 | 待补充 |
| 问题改写 / 查询路由 | 待补充 |
| 检索结果生成（Prompt + ChatModel） | 待补充 |

## 目录约定

```text
ai-framework/rag/
├── docs/                     # 章节文档
│   ├── README.md             # 本文件：章节索引与写作约定
│   ├── 混合检索.md            # 向量 + BM25 召回，RRF 融合
│   └── 重排序.md              # qwen3-rerank 对融合候选精排
└── testdata/                 # 评测语料（入库与效果对比用）
    ├── 星辰智能家居用户手册.pdf   # 检索对比测试语料（fileName=星辰智能家居用户手册）
    └── 检索效果评测问题集.md      # 14 道评测题 + 三种检索方式实测对比结果
```

新增章节时：

- 文件名直接使用中文主题名（如 `重排序.md`），不使用数字编号；
- 在本文件「章节索引」中补上链接并把状态改为 ✅；
- 新的评测语料或业务文档放入 `testdata/` 目录，并在所属章节文档的「评测语料」小节登记文件名与用途；
- 章节内统一使用下面的结构：

```markdown
# 章节标题

## 1. 本章目标
## 2. 整体流程
## 3. 代码结构
## 4. 为什么这样写
## 5. 涉及的代码文件
## 6. 参考资料
## 7. 怎么使用
## 8. 验证方式
## 9. 已知限制与后续优化
```

## 快速开始

首次运行前，复制 `.env.example` 为 `.env` 并填入 DashScope 密钥（`.env` 已被 gitignore，不会进仓库）：

```bash
cp .env.example .env   # 放在 service 根目录或 ai-framework/rag/ 均可，填入真实 DASHSCOPE_API_KEY
```

```bash
cd /Users/momo/AILearn/LLMentor/LlMentor/service
# -s 指定阿里云镜像：绕开 ~/.m2/settings.xml 里不可达的公司 Nexus
JAVA_HOME=<JDK17+ 路径> ./mvnw -s .mvn-aliyun-settings.xml -pl ai-framework/rag spring-boot:run
```

服务默认端口 `8083`，混合检索章节见 [混合检索.md](./混合检索.md)，重排序章节见 [重排序.md](./重排序.md)。
