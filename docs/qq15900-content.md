# QQ 15900 内容读取证据

本地证据位于 build/qq-15900，来自设备 QQ 9.3.55 / 15900 APK；反编译输出不纳入仓库。

- PicElement 的构造器不初始化 sourcePath / thumbPath。仅检查这两个字段会漏掉原生缓存。
- com.tencent.mobileqq.aio.utils.ap.a/c 使用 RichMediaFilePathInfo 和 assembleMobileQQRichMediaFilePath。图片 elementType=2；downloadType=1 为原图，2 为缩略图；缩略图尺寸 720、0、198 来自 ap.d。
- AIOPicDownloader.a.a 构造 RichMediaElementGetReq，填入 msgId、peerUid、chatType、elementId、downloadType、thumbSize。注册 IKernelMsgListener 后调用 getRichMediaElement。
- 请求的 msgId/chatType/peerUid 分别取自 AIOMsgItem.C0/B0/D0：优先用 z（转发根参数），其次 y（引用参数），最后才是原始 MsgRecord。ForwardMsgProcessor（com.tencent.mobileqq.multiforward.msglist.a）从 key_multiforward_root_msg_record 读取根参数，通过 o2 写入 z；E0/w0 分别读取 z/y。下载元素仍使用子消息 elementId。
- AIOPicDownloader$d 按有效下载 msgId 和 elementId 关联回调；NTLibraDownloader 接受 fileDownType=0 的通用成功通知及 fileDownType=1 的原图成功通知，缩略图成功不能完成原图请求。
- NTLibraDownloader 的完成回调使用 FileTransNotifyInfo.trasferStatus == 4 判断成功，5/6 为失败，并读取 filePath。
- AIOMsgServiceWithContext$getMultiMsgs$1 显式使用 getMultiMsg(Contact, rootMsgId, parentMsgId, IGetMultiMsgCallback)。回调 onResult(int, String, ArrayList<MsgRecord>)。
- QfavUtil.x 在没有嵌套父消息时令 parentMsgId 等于 rootMsgId。嵌套记录保留 root，parent 指向当前卡片记录。
- 引用图片的有效下载地址不能复用于引用卡片正文。仅把 root 改成引用预览卡片 ID 仍不完整：QQ 的 ReplyClickHandler 先用 getReplyMultiFwdReferenceMsg(Contact, 完整 ReplyElement, callback) 取得可打开的卡片，再以返回卡片 ID 作为 root/parent 调用 getMultiMsg。转发详情内部引用卡片保留外层 root。
- com.tencent.mobileqq.aio.utils.ar.e 用 msgType == 11 && subMsgType == 7 识别合并转发，不能仅依赖 Ark JSON。

实现：MessageReader 在宿主边界快照 MediaLocation 并构造独立 ContentLocation。前者控制图片出现位置，后者控制正文所属会话与转发根。普通引用图片使用引用出现边的有效下载地址，原文 ID 不充当下载 msgId。ReplySourceResolver 保留完整引用 token 并取得可读来源，ReferenceResolver 处理普通消息或转发集合内的精确定位，KernelContent 统一原生内容调用。图片缓存及通知生命周期仍由 KernelMediaTransport/MediaDownload 管理。ReplyDialog 先显示面板再执行可取消的读取。模型请求只在读取成功后启动；合并转发预览不能代替正文。

领域层以 ChatMessage.parts 为唯一内容表示：Text、Image(sourcePath, hash)、Reply(targetMessageId, resolved, excerpt, senderId)、Forward(children) 和 Unsupported(type, rawPayload)。text/images 仅是当前消息自身内容的派生属性，不包含引用作者正文；原可独立存储的兼容投影已删除。

目标在长按菜单操作时捕获为 MessageSelection(account/chatType/peer/guild/msgId)，每次读取前后验证，重试不能悄悄切换目标。HistoryPolicy 来自该次生成的配置快照。

ReplyElement 的 sourceMsgIdInRecords 和 replayMsgId 用于解析被引用消息；replayMsgSeq 用于精确序号匹配。replayMsgRootMsgId 是根定位信息，不再把它当成引用子消息的别名。当前 AIO 和各顶层转发根分别建立索引；先登记一批转发子记录再递归解析，使同批子消息之间可以互相引用。无完整记录时仍保留 QQ 的 sourceMsgText、senderUidStr 和 sourceMsgIsIncPic / sourceMsgTextElems.picElem 给出的图片标识，摘要不能充当图片正文。

QQ 自身的 com.tencent.mobileqq.aio.msg.ae 构造器按 sourceMsgIdInRecords 从 MsgRecord.records 查原文，U2() 返回缓存的引用来源。MessageReader 在主线程快照此缓存；U2()/records 仅附属于当前引用边，不登记为普通历史或转发子记录。其 ID/序号/作者须匹配引用，原始 peer 可以不同于当前会话。只有 getMultiMsg 返回的正文才登记为转发子记录；未展开卡片明确 loaded=false。来源查询结果只进入本次读取索引，不作为普通历史持久化。

AIOReplyComponent.i3 在未缓存原文时，普通引用调用 getSourceOfReplyMsg(Contact, 当前引用消息的 msgId, replayMsgSeq, IMsgOperateCallback)。第二个 long 不是被引用消息 ID。replayMsgSeq=0 且有 clientSeq/time 的旧式引用使用 getMsgByClientSeqAndTime；没有这组字段、仅有明确 ID 时使用 getMsgsByMsgId。普通会话结果须匹配账号、会话、作者及定位字段。本地缓存中同序号但作者不符的记录不能阻止正确的原生查询。超时、取消和迟到回调不写入新一轮索引。

转发内没有缓存的引用使用 getSourceOfReplyMsgV2(Contact, rootMsgId, 当前引用消息 msgId, callback)，参数经 AIOReplyComponent.i3 核对。来源决定唯一查询路由，失败不轮流试其它 API 或 ID。普通会话引用合并转发在确定来源类型后调用 getReplyMultiFwdReferenceMsg；QQ 的 openMultiForward 回调取第一条卡片并打开，本地将它绑定到提交的引用边，允许卡片 ID 与展示 ID 不同，不混入普通历史。目标引用明确包含图片却缺少正文时，在 ContextPlan 阶段中止，不让主模型用摘要猜图。

2026-10-31 02:42:47.546 的现场失败是 PREPARING/FORWARD/resultCode=4，设备安装包与上轮构建 SHA-256 一致。已确认旧实现缺少引用转发专用来源解析；数值码 4 的具体内核语义未证实，不能据此断言资源过期、权限不足或消息不存在。详细取证与验收范围见 unified-message-reading-2026-10-31.md。

所有图片在本次 ContextPlan 中获得稳定 img ID 和全部出现位置。优先级依次是目标自身、目标引用/转发、历史；同优先级按中文 2/3 字片段相关性、时间和元素顺序选择。默认选择八张，只解析/下载这些媒体；媒体 ID 与提示词、HTTP 附件标签共用，选图排序不再制造第二套编号。原生媒体缓存键包含聊天/转发根、消息 ID、元素 ID，避免不同命名空间碰撞。

可用 QQ 缓存包括缩略图，HTTP 图像还会经过最长边约 1024 像素的采样和 JPEG 编码，因此 UI 与提示词称为“图片”而非“原图”。独立视觉模式要求每张选定图片有完整描述，主模型仅收到描述。取消等待会解绑下载监听，不中止 QQ 自身可能在用的下载。

下载等待保留 30 秒。状态 5/6 立即返回 QQ 错误码和服务端码；状态 4 必须有可读非空文件；非终态继续等待。成功、失败、取消、提交异常及超时都解绑同一服务上的监听；迟到回调不能污染重试。不因失败跳过图片、不伪造描述、不自动重复下载，也不把未知原因描述成网络故障。

日志 tag 为 QAI：ContentRead 为每次内容查询记录 request、route、submit/callback/complete/failed/cancelled、返回码和条数。route 区分 BY_ID、REFERENCE、LEGACY_REFERENCE、FORWARD_REFERENCE、QUOTED_FORWARD、FORWARD；错误和超时提示带读取追踪号，所有路由共享等待、取消和超时生命周期。References ready 统计通用引用索引命中，不包括引用边缓存。Content indexed、Context ready 和 MediaRead 保留原有数量及媒体诊断。日志不记录账号、peer、消息 ID、正文、完整 ReplyElement 或图片路径。Reply failed 保留阶段、操作类型、追踪号及数值返回码，去除外部异常文本。可用 adb logcat -v threadtime -s QAI 查看；不要清空旧日志后再调查已发生的问题。

验证边界：本地测试覆盖嵌套转发根地址、同子消息 ID 的不同根隔离、同步/通用回调、终态错误、不可读文件、取消/迟到通知、超时诊断、日志脱敏及图片失败阻断模型调用；另有嵌套正文、图片归属、JSON 数组和实际 HTTP image_url 负载测试。原生接口签名及参数来自 APK 调用点。实际 QQ 下载和转发回调仍需在设备上验收，不能以编译通过替代。
