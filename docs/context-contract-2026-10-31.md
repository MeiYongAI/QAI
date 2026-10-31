# 上下文理解额外字段导致的间歇失败

现场 QQ 进程 26170。设备日志仅保存在本地 build/qai-analysis/context-validation-followup-20261031.log，不随源码发布。

- 13:42:26.337 与 13:42:33.807：PREPARING 阶段失败，contextFailure=UNKNOWN_FIELD stage=INITIAL path=$.unknown。调用点为当时 ContextDecision.kt:98 的顶层未知字段分支。
- 13:43:45.284：上下文规划成功，保留 7 条背景，无选中图片。
- 13:43:46.355：Candidates ready generation=3 count=4。
- 已安装 APK 于 13:41:10 更新，现场重新拉取并核对 SHA-256 为 08C3390A020A464C6A01A3C55668C71A80AF429F0855162D9E110BA7D64F10F5，与上一轮构建一致。

可确定两次失败均由模型响应多出顶层字段触发，发生在候选生成之前。日志未保存原响应和具体字段名，无法确认额外字段是什么，也不能证明被拒绝响应中的其它字段全部有效。不能把新增的身份输入字段当作已确认的返回字段。

请求使用 response_format={"type":"json_object"}，该模式不约束成员集合。原解析器却将任何额外成员当作整个理解无效，使输出字段的波动直接中断生成；重试后遵守字段集合即可通过。这解释了本次先失败、重新生成又成功的现象。

修订后的消费协议：

- 继续严格解析完整 JSON，提取四个必需顶层字段与事实项三个必需字段。
- 顶层及事实项的其它成员通过 JsonReader.skipValue 消费，不进入计划、持久化状态或后续模型提示，也不能定义合法证据集合或改变目标。
- 必需字段缺失、类型错误、空内容、重复字段/ID、未知消息/媒体来源仍拒绝；不将错误字段转换、补齐或替代。跳过成员也必须是合法 JSON 值。
- 明确区分输入证据结构与输出结构，身份和交谈关系仅用于分析，结论仍写入 focus 与 facts[].text。
- 没有新增模型重试、Schema 要求、全历史回退或候选生成次数。

验证：testDebugUnitTest、lintDebug、assembleDebug 成功；253 项 JVM 测试，0 失败、0 错误、0 跳过；Lint 0 错误、328 条警告。覆盖额外标量/对象/数组在两个理解阶段不改变决策、不污染状态，额外字段不能补充缺失字段或授权虚构 ID，畸形 JSON 与重复字段仍拒绝，错误日志不泄露模型字段，以及控制器单次理解后进入候选阶段且不读取额外成员指定的图片。

构建日志：build/qai-analysis/context-contract-build-20261031.log。校验记录：build/qai-analysis/context-contract-verification-20261031.json。

新 APK：app/build/outputs/apk/debug/app-debug.apk，SHA-256 为 EE11D86DEF6AA55F1D079722DA5A50DC9BCE3EB6B219569B96D41C3F41540960。未安装新包、未调用用户模型接口，也没有原失败响应可供逐字重放；本次证明的是日志故障类型与解析行为修复，实际模型表现仍待新包验证。
