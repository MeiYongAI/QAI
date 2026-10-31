# GalQQ 候选生成对照分析

本文记录 2026-10-30 当时的分析与中间实现。后续已改用 json_object，并要求成功候选非空；当前协议见 [主动回复设计](manual-reply-design.md)，下文的 JSON Schema 与空候选行为不代表 1.2.0。

分析日期：2026-10-30。源码快照：[GalQQ c942562](https://github.com/yiyihuohuo/GalQQ/tree/c942562cf15e7e9fec0b024adc7cc73fb0fb4b3d)。仅静态分析，未运行或安装 GalQQ。

## 生成流程

1. MessageInterceptor 读取目标消息和历史、选择提示词、处理图片，向 AiRateLimitedQueue 提交一次选项生成任务（MessageInterceptor.java:380–527）。
2. 默认提示词明确要求三个选项，并规定支持、互动、推进三种侧重；输出要求是一个包含 options 字符串数组的 JSON 对象（ConfigManager.java:303–345）。
3. HttpAiClient 将提示词、上下文和目标消息放入一次普通 Chat Completions HTTP 请求。请求体包括 model、messages 及可选 temperature/max_tokens/reasoning_effort；没有 response_format、json_schema、n 或 stream 参数（HttpAiClient.java:1062–1087、1376–1403）。一条模型正文包含整组选项，并非每个选项一次请求。
4. 读取完整 HTTP 响应，从 choices[].message.content 提取正文，再解析 options 数组；也接受 replies、answers、responses 和字符串类型的 choices（HttpAiClient.java:1632–1695、2138–2183）。
5. 解析器会依次尝试 JSON、Markdown 代码块、混合文本、不完整 JSON、旧版 ||| 分隔、编号列表和纯文本行（HttpAiClient.java:1804–1889）。这些是宽松提取策略，不是服务端结构保证，也不能仅凭源码断言每种格式都可靠。
6. 少于三项会失败（HttpAiClient.java:1448）。格式错误在主队列中静默重新请求，连续格式错误最多尝试五次，即首次加四次重试；另有 429 退避。仍失败才展示重新加载按钮（AiRateLimitedQueue.java:252–328）。
7. 成功后缓存列表，界面逐项创建按钮（MessageInterceptor.java:499–509、2559）。界面本身可遍历任意列表，但提示词及验收条件仍以三项为中心。

结论：可借鉴的是一次请求返回完整数组、界面消费类型化列表。其固定三项、宽松格式提取和静默重试不符合本次 QAI 的约束。

## QAI 失败证据与边界

已有 candidate-logcat.log 在 03:56:48.000、03:57:23.711、03:59:13.424 均记录 GENERATING 阶段的 CandidateParser.parse(PromptComposer.kt:103) 异常。旧实现依赖独立行 <<<OPTION>>> 标记，模型输出与该协议不匹配会使整组选项失败。日志没有原始模型正文，不能推断具体偏离形式，也不能将这几次失败归因于 JSON Schema：它们发生在旧分隔符实现中。

本次只读获取的设备 QAI logcat 为空，未得到新的失败证据。当前本地实现已使用 strict JSON Schema；服务商/模型不支持该参数、返回不符合结构的内容，仍可能失败。没有调用用户模型接口，不能声称已确认当前服务支持它。结构化请求解决分隔符歧义，但不会消除网络、服务能力、拒绝或截断问题。

## 本次修正

移除提示词、JSON Schema 和领域校验中的至少两条限制。候选数量完全由模型决定，单条正常展示，空数组作为正常完成但没有候选的状态提示用户，不自动补齐或重新请求。空白字符串、重复内容、类型错误与截断仍独立校验，不与候选数量混为一谈。

本地 testDebugUnitTest、lintDebug、assembleDebug 成功：91 项测试、0 失败、0 错误；Lint 0 错误、330 警告。新增覆盖一条和零条候选的 HTTP、解析和控制器行为。未安装或进行真机生成验收。

APK SHA-256：edbdb0fdac1ef1c739a1f1b0480efbe7dea108558c47e48b6d832d8b493b2016。
