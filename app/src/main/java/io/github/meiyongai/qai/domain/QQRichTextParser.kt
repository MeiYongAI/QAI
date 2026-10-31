package io.github.meiyongai.qai.domain

import java.util.regex.Pattern

object QQRichTextParser {

    sealed class RichSegment {
        data class Text(val text: String) : RichSegment()

        data class At(
            val atType: Int,
            val uid: String,
            val uin: Long,
            val displayContent: String
        ) : RichSegment()
    }

    fun parseRichText(
        rawText: String,
        targetUid: String? = null,
        targetUin: Long? = null,
        targetNick: String? = null
    ): List<RichSegment> {
        if (rawText.isEmpty()) return emptyList()

        val tokenPatterns = mutableListOf<String>()

        // 1. CQ 码 @: [CQ:at,qq=123456], [CQ:at,uin=123456], [CQ:at,uid=u_xxx], [CQ:at,all=true]
        tokenPatterns.add("""\[CQ:at,(?:qq|uin)=(\d+)\]""")
        tokenPatterns.add("""\[CQ:at,uid=([a-zA-Z0-9_\-]+)\]""")
        tokenPatterns.add("""\[CQ:at,(?:all=true|type=all)\]""")

        // 2. 全体成员 @ 文本
        tokenPatterns.add("""@全体成员(?:\s+|$)""")

        // 3. Only an exact known nickname can become a target mention.
        val cleanNick = targetNick?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanNick != null) {
            tokenPatterns.add("""@${Pattern.quote(cleanNick)}(?:\s+|$)""")
        }

        val combinedRegex = Pattern.compile(tokenPatterns.joinToString("|"))
        val matcher = combinedRegex.matcher(rawText)

        val result = mutableListOf<RichSegment>()
        var lastEnd = 0

        while (matcher.find()) {
            val start = matcher.start()
            val end = matcher.end()

            if (start > lastEnd) {
                val plainText = rawText.substring(lastEnd, start)
                addTextSegment(result, plainText)
            }

            val matchedStr = matcher.group()
            val segment = resolveAtSegment(
                matchedStr = matchedStr,
                targetUid = targetUid,
                targetUin = targetUin,
                targetNick = cleanNick
            )

            if (segment != null) {
                result.add(segment)
            } else {
                addTextSegment(result, matchedStr)
            }

            lastEnd = end
        }

        if (lastEnd < rawText.length) {
            val remainingText = rawText.substring(lastEnd)
            addTextSegment(result, remainingText)
        }

        return result
    }

    private fun resolveAtSegment(
        matchedStr: String,
        targetUid: String?,
        targetUin: Long?,
        targetNick: String?
    ): RichSegment.At? {
        if (matchedStr.startsWith("[CQ:at,all=true]") || matchedStr.startsWith("[CQ:at,type=all]")) {
            return RichSegment.At(atType = 1, uid = "", uin = 0L, displayContent = "@全体成员 ")
        }
        if (matchedStr.startsWith("[CQ:at,qq=") || matchedStr.startsWith("[CQ:at,uin=")) {
            val prefix = if (matchedStr.startsWith("[CQ:at,qq=")) "[CQ:at,qq=" else "[CQ:at,uin="
            val uinStr = matchedStr.removePrefix(prefix).removeSuffix("]")
            val uin = requireNotNull(uinStr.toLongOrNull()) { "@ 账号超出数值范围" }
            require(uin > 0) { "@ 账号必须大于零" }
            val display = "@$uin "
            return RichSegment.At(atType = 2, uid = "", uin = uin, displayContent = display)
        }
        if (matchedStr.startsWith("[CQ:at,uid=")) {
            val uid = matchedStr.removePrefix("[CQ:at,uid=").removeSuffix("]")
            return RichSegment.At(atType = 2, uid = uid, uin = 0L, displayContent = "@用户 ")
        }
        if (matchedStr.startsWith("@全体成员")) {
            return RichSegment.At(atType = 1, uid = "", uin = 0L, displayContent = "@全体成员 ")
        }
        if (matchedStr.startsWith("@")) {
            val effectiveNick = targetNick ?: "对方"
            val effectiveUid = targetUid.orEmpty()
            val effectiveUin = targetUin ?: 0L
            if (effectiveUid.isNotEmpty() || effectiveUin > 0L) {
                return RichSegment.At(
                    atType = 2,
                    uid = effectiveUid,
                    uin = effectiveUin,
                    displayContent = "@$effectiveNick "
                )
            }
        }
        return null
    }

    private fun addTextSegment(list: MutableList<RichSegment>, text: String) {
        if (text.isEmpty()) return
        val last = list.lastOrNull()
        if (last is RichSegment.Text) {
            list[list.size - 1] = RichSegment.Text(last.text + text)
        } else {
            list.add(RichSegment.Text(text))
        }
    }

    fun normalizeForInputBox(rawText: String): String {
        var result = rawText
        result = result.replace(Regex("""\[CQ:at,(?:all=true|type=all)\]"""), "@全体成员 ")
        result = result.replace(Regex("""\[CQ:at,(?:qq|uin)=(\d+)\]""")) { "@${it.groupValues[1]} " }
        result = result.replace(Regex("""\[CQ:at,uid=([a-zA-Z0-9_\-]+)\]""")) { "@${it.groupValues[1]} " }
        return result
    }
}
