# QAI 统一消息来源读取与引用卡片修复

## 现场证据

2026-10-31 02:42:47.546，设备 QQ 9.3.55 / 15900 的 QAI 日志：

    Reply failed phase=PREPARING
    ContentQueryFailure [contentQuery=FORWARD resultCode=4]
    KernelContent.kt:95

日志保存在 build/qai-analysis/quoted-card-code4-20261031-024247-qai.log。发生在正文准备阶段的 getMultiMsg 回调，尚未进入上下文理解或候选模型请求。现场安装包拉取为 quoted-card-code4-installed.apk，SHA-256 与上轮构建相同：

    1F39CE3471DBCBF969A3CCDD3D1702FDEE8ADDFF87C0435F2FF7215E7E9A641D

这确认用户运行了上次修复包。错误码 4 的内核定义没有核实；不能将它直接解释为过期、无权限或不存在。

## 已证实的调用链缺口

QQ 普通会话点击引用的合并转发时，不直接把引用预览的 MsgRecord.msgId 传给 getMultiMsg。它先用完整 ReplyElement 调用 getReplyMultiFwdReferenceMsg，取返回卡片，再使用这张卡片的 ID 打开正文。

本地 APK 调用依据：

- build/qq-15900/com.tencent.mobileqq.aio.reply.ReplyClickHandler.java：g() 中普通会话与转发详情分支不同；普通会话提取完整 ReplyElement，调用 AIOMsgService.h。
- build/qai-analysis/code4-native/com.tencent.mobileqq.aio.msg.service.AIOMsgService$getReplyMultiFwdReferenceMsg$1.java:73：将 Contact、完整 ReplyElement、IMsgOperateCallback 传入专用接口。
- 同目录 ReplyClickHandler$openMultiForward$3$1.java:83-89：取返回列表首条 MsgRecord，以其 msgId 打开详情。
- 同目录 com.tencent.qqnt.aio.utils.x.java：d() 中无外层根时使用返回卡片 ID，嵌套详情保留外层根，parent 指向当前卡片。
- 同目录 com.tencent.mobileqq.aio.utils.ar.java:97-99：msgType=11、subMsgType=7 标识合并转发，不能仅判断 Ark JSON。
- build/qq-15900/aio-reply-component.java:756-791：旧式引用按 clientSeq/time 查询；转发内部引用使用 getSourceOfReplyMsgV2(Contact, outerRoot, quotingChildId, callback)；普通引用使用 getSourceOfReplyMsg(Contact, quotingMessageId, sourceSequence, callback)。

上轮只将图片出现地址改为预览卡片 ID，遗漏专用的引用卡片解析步骤。这是可以从宿主调用链直接核实的实现缺陷；新流程在真机上的成功率仍需安装后验证。

## 统一读取规则

    用户选择消息
      -> 固定账号、会话、目标快照
      -> 解析消息类型与内容命名空间
      -> 普通元素直接读取；引用进入统一来源解析
      -> 先检查该引用附带的来源，再检查对应命名空间中的原文
      -> 按来源类型选择确定的 QQ 原生接口
      -> 引用合并转发先取得可打开卡片
      -> 使用正确 root/parent 展开正文，递归保留来源关系
      -> 按上下文规划选择必要媒体
      -> 生成候选，用户选择插入或发送

| 来源 | 原生操作 | 关键参数 |
| --- | --- | --- |
| 普通引用，有消息序号 | getSourceOfReplyMsg | 当前引用消息 ID、原文序号 |
| 普通旧式引用，序号为 0 | getMsgByClientSeqAndTime | 客户端序号、时间 |
| 普通来源，仅有明确 ID | getMsgsByMsgId | 候选原文 ID |
| 转发内部未缓存的引用 | getSourceOfReplyMsgV2 | 外层 root、当前引用子消息 ID |
| 普通会话引用合并转发 | getReplyMultiFwdReferenceMsg | 当前 Contact、完整 ReplyElement |
| 可读取的合并转发正文 | getMultiMsg | 外层 root、当前卡片 parent |

接口由来源类型决定。失败不轮流试地址，不自动换 API，不把卡片摘要当正文，不新增模型格式修补请求。

### 职责与隔离

- ContentLocation：正文的会话及转发根；ForwardAddress：正文 root/parent。
- MediaLocation：图片出现边的有效下载地址。修改图片地址不改变正文命名空间。
- ReplySourceResolver：保留完整引用 token，将解析结果绑定到当前引用边。允许专用接口返回不同卡片 ID。
- ReferenceResolver：匹配普通原文或当前转发集合的引用，检查发送者、序号及普通会话归属。
- MessageReader：按类型递归构造 MessagePart。QQ 明确标识的合并转发作为卡片处理；其它混合消息继续逐元素解析。
- KernelContent：所有正文接口使用同一回调、等待、取消、超时与错误诊断逻辑。

U2()/MsgRecord.records 是该条引用附带的来源，不再登记成普通历史或转发正文。附带来源可以保留原始 peer，不强行要求等于当前聊天。原生引用查询结果仅缓存于本次读取；持续历史仍由已观察到的正常消息维护。只有 getMultiMsg 返回的正文才能登记为转发子集合。未展开的历史卡片保留 loaded=false。

普通引用图片沿引用出现边下载；转发图片保留外层根。循环检测、撤回检查、账号变化检查和取消检查继续执行。历史窗口、媒体预算及候选条数规则没有在本次改为固定数值。

## 排查方式

所有内容查询产生 ContentRead 日志，包含 request、route、事件、返回码及返回条数。route 区分 BY_ID、REFERENCE、LEGACY_REFERENCE、FORWARD_REFERENCE、QUOTED_FORWARD、FORWARD。

普通会话引用卡片的正常阶段顺序为 QUOTED_FORWARD 完成，然后 FORWARD 读取正文；无缓存原文时此前可能有 REFERENCE。失败提示带读取追踪号，Reply failed 保留路由和数值码。这样可以区分“定位引用卡片失败”与“卡片正文读取失败”。日志不含 QQ 账号、peer、消息 ID、聊天内容、完整 ReplyElement 或 API Key。

## 本次验证

- testDebugUnitTest、lintDebug、assembleDebug 成功。
- 234 项 JVM 测试，0 失败、0 错误、0 跳过；相较上轮新增 17 项。
- 6 项 SQLite 契约检查通过。
- Lint 0 错误、328 条警告；没有通过抑制告警隐藏问题。
- 新回归覆盖完整引用 token、卡片 ID 映射、外层根保持、转发引用路由、旧式 clientSeq/time、引用边隔离、错误传播、超时与取消、引用内容归属目标证据。
- JVM 路由测试使用假的原生返回值，未在设备上调用这些接口。它们不是 QQ 内核端到端测试。
- 模块描述改为“QQ 聊天 AI 助手”；aapt2 已核对打包后的 app_desc 和 AndroidManifest 的引用。

最终 APK：app/build/outputs/apk/debug/app-debug.apk。

    SHA-256 3E0645DB7B187B4C9A81A9EBC013B5EBA82602A2234FFC2AE9260629379B38B8

构建日志：build/qai-analysis/unified-content-final-build-20261031.log。机器可读结果：build/qai-analysis/unified-content-verification-20261031.json。

本次未安装 APK、未重启 QQ、未调用用户模型、未发送聊天消息。临时设备日志采集已停止。

## 待真机验收与能力边界

重点复测原来的“选E”及其引用卡片，并覆盖普通文字、引用文字/图片、直接合并转发、转发内部引用和嵌套卡片。检查内容日志中的专用卡片定位及正文阶段，同时检查候选是否真正对应引用正文。新包安装后的成功回调尚未取得，因此不能宣布所有消息已在真机正常工作。

统一流程解决来源路由问题，不代表可以恢复 QQ 已撤回、过期或拒绝返回的内容。当前会话支持仍为好友私聊和群聊；视频内容、未转写语音及未知元素仍保留明确的不支持表示，本次未新增音视频识别。必须依据真实可读证据生成，不以编造正文实现表面成功。
