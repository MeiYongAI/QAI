# QAI 说话人与交谈对象归属修复

## 结论与证据边界

代码中存在会促成“别人对第三人说话，被当作对当前账号说话”的输入缺陷。没有取得该次错误候选的完整原始请求，因此不把本次静态发现宣称为已重放的唯一原因。此次修复覆盖可以确认的数据丢失和理解链路缺口，实际模型表达仍需真机验证。

已确认的旧行为：

1. MessageReader 对 TextElement 仅取 content，丢掉 atType、atNtUid、atUid。发送端虽然支持 @，接收端却把 @ 对象变成普通可见文字。同名、改名、仅 UIN 定位等情况下，模型无法可靠知道它 @ 了谁。
2. Conversation 没有明确的当前账号 UID 快照，只有会话账号 UIN 和每条消息的 fromSelf。当前账号没出现在近期聊天时，无法可靠将 @ 的 UID 与本人身份关联。
3. 提示词强调“为本人回复选中消息”，却没有明确区分回复参与者与原文交谈对象。选中消息是主动参与，不是原话在对本人说话的证据。
4. 引用与转发按来源编号归属顶层消息，但来源归属不等于作者归属。未明确强调这一差别，容易把内层“我/你”带到外层。
5. 上下文展开后仅依据文字变化和新增媒体决定是否重新理解；作者、@ 或引用关系变了但文字相同时，仍会沿用旧理解。
6. 记忆压缩只泛泛要求保留说话人，没有统一处理第一/第二人称与交谈对象。错误归属有机会沿派生摘要继续传播。

## 与 MaiBot 的区别

核对的是本地 .research/MaiBot，提交 2a9af62cec37035d29237acbe2cf3adceb700b27，未声明远端最新版，也不据此保证 MaiBot 永不误判。

- src/chat/message_receive/message.py:366：保留结构化 AtComponent 的目标用户信息，显示昵称不替代目标身份。
- 同文件 :429：ReplyComponent 独立保存目标消息作者、目标内容，并呈现“回复了某人的消息”。
- src/chat/utils/utils.py 的 _has_at_component_targeting_bot：通过结构化 @ 与自身账号比较判断是否被 @。
- src/maisaka/context/planner_messages.py：规划消息保留 quote 和 is_self_message。
- src/services/memory_flow_service.py:407：将目标人物原话中的“我/我的/自己”改写为关于目标人物的第三人称事实。
- src/maisaka/turn_trigger/reply_likelihood.py:24、66、80：自动触发还区分 at_other，并降低对别人交谈的自动回复概率。

QAI 的产品要求是用户主动选择后提供候选，因此借鉴身份和交谈关系的表达，不照搬自动触发时的不回复决策。面对 A 与 B 的交谈，当前账号仍可参与，但不冒充 B，也不认领 A 或 B 的经历和承诺。

## 实现

原生 TextElement 的字段依据 build/qq-15900/com.tencent.qqnt.kernel.nativeinterface.TextElement.java；当前 UID 的读取依据 mqq.app.AppRuntime.java:516 的 getCurrentUid。RecordCodec 原本已保存完整 QQ MsgRecord JSON，所以既有本地快照中的 @ 字段可以直接读取，不需要数据库迁移。

- MessageTextReader 保留文本原位的 @ 元数据；普通手输 @昵称不自动变成真实 @ 身份。
- MessagePart.Text 附带 MessageMention。ChatMessage 保留 senderUid 与 senderUin，Conversation 固定当前回复账号的 UID/UIN。
- UID 与 UIN 是两种命名空间，分别比较；两边都有 UID 时不让冲突的 UIN 覆盖 UID。没有足够身份时标记未知，不依靠昵称匹配。
- DialoguePerspective 从消息自身生成说话人、原生 @ 对象和引用作者证据。它不递归吸收内层 @，也不将引用作者武断设为唯一收件人。
- ContextEvidence、最终 PromptComposer 和存储的目标证据使用同一关系表示；群聊无明确对象时保留 not_explicit。
- 统一规则明确：主动选中不证明原话在对本人说；第一人称默认随本条作者，显式转述按转述者；第二人称结合 @、引用及承接推断。引用/转发各自保留说话人。
- 上下文展开校验包括 senderUin 和含 @ 身份的文本片段；新增引用作者、引用关系或其它正文结构也会触发基于新证据的理解。
- 理解和记忆压缩统一要求保留第三人称归属。历史摘要标为派生线索，以原始证据为准。既有摘要不会未经证据被批量改写。
- 内置默认角色改为表达立场要求，避免笼统“始终代入”覆盖人物关系；用户自定义角色不被改写，其风格也不能改变事实归属。

没有给模型新增必须生成的身份协议字段，没有额外的候选纠错请求。原有 CONTEXT/CANDIDATES 输出结构和候选数量规则保留。

## 验证

新增 16 项回归，覆盖：

- QQ 原生文本快照还原后保留 UID/UIN、旧式 UIN、@全体和未知类型。
- 手输 @ 文本不伪造结构化对象。
- 同名 A 对 B 说“我明天请你吃饭”，回复账号是 C：A 为第一人称作者、B 为 @ 对象、C 为回复身份。
- 引用/转发内 @ 本人不提升为外层消息 @ 本人。
- 群聊没有明确对象时保持未知，未解析引用不编造身份。
- 理解、候选提示和保存证据使用相同关系。
- 展开时偷偷更换 @ 对象被拒绝；文字不变但引用作者补全会再次理解。
- 记忆压缩收到原作者、交谈对象及统一归属规则。

本地 testDebugUnitTest、lintDebug、assembleDebug 已通过：250 项 JVM 测试，0 失败、0 错误、0 跳过；Lint 0 错误、328 条警告。编译保留既有系统 API 弃用提示。最终构建日志与 SHA-256 记录在 build/qai-analysis/dialogue-perspective-final-build-20261031.log 和 dialogue-perspective-verification-20261031.json。

测试验证实际传递给各阶段的数据及规则，不用假的模型输出声称真实模型语义已验收。未安装 APK、重启 QQ、调用用户模型接口或发送聊天。最终仍需观察新包在实际群聊中的候选，不能保证任意歧义语句都能被模型无误理解。
