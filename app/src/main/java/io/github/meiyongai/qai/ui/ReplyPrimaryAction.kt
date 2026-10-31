package io.github.meiyongai.qai.ui

import io.github.meiyongai.qai.domain.ReplyPhase
import io.github.meiyongai.qai.domain.ReplyState

internal enum class ReplyPrimaryAction(val label: String, val enabled: Boolean = true) {
    WAIT("准备中", false),
    STOP("停止生成"),
    SELECT("发送", false),
    SEND("发送"),
    SENDING("正在发送…", false),
    RETRY("重新生成"),
    NONE("", false),
}

internal fun ReplyState.primaryAction(): ReplyPrimaryAction = when {
    phase in setOf(ReplyPhase.PREPARING, ReplyPhase.GENERATING) -> ReplyPrimaryAction.STOP
    phase == ReplyPhase.SENDING -> ReplyPrimaryAction.SENDING
    canSubmit -> ReplyPrimaryAction.SEND
    terminal -> ReplyPrimaryAction.NONE
    phase == ReplyPhase.READY -> ReplyPrimaryAction.SELECT
    phase in setOf(ReplyPhase.ERROR, ReplyPhase.STOPPED) -> ReplyPrimaryAction.RETRY
    else -> ReplyPrimaryAction.WAIT
}
