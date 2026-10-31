package io.github.meiyongai.qai.ui

import android.app.Activity
import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.text.TextUtils
import android.transition.ChangeBounds
import android.transition.Fade
import android.transition.TransitionManager
import android.transition.TransitionSet
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.core.widget.NestedScrollView
import io.github.meiyongai.qai.core.Services
import io.github.meiyongai.qai.core.failureDetails
import io.github.meiyongai.qai.data.settings.SettingsRepository
import io.github.meiyongai.qai.domain.Conversation
import io.github.meiyongai.qai.domain.HistoryPolicy
import io.github.meiyongai.qai.domain.MessageSender
import io.github.meiyongai.qai.domain.ReasoningPhase
import io.github.meiyongai.qai.domain.ReplyController
import io.github.meiyongai.qai.domain.ReplyPhase
import io.github.meiyongai.qai.domain.ReplySession
import io.github.meiyongai.qai.domain.ReplyState
import io.github.meiyongai.qai.host.SettingsLauncher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.Locale

/** Presentation only: the controller remains the sole owner of generation and sending. */
class ReplyDialog(
    private val activity: Activity,
    private val loadConversation: suspend (HistoryPolicy) -> Conversation,
    private val sender: (Conversation) -> MessageSender,
    private val services: Services,
    private val palette: ReplyPalette,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val controller = ReplyController(
        scope = scope,
        loadOptions = { SettingsRepository.replyOptions(activity) },
        loadSession = { policy ->
            val conversation = loadConversation(policy)
            ReplySession(conversation, sender(conversation))
        },
        chat = services.transport,
        vision = services.transport,
        memory = services.memory,
        contextPlanner = services.planner,
        reportPlan = { plan -> Log.i("QAI","Context planned: observed="+plan.conversation.evidence.observedMessages+
            ", history="+plan.conversation.history.size+", inventoryImages="+plan.media.size+", selectedImages="+plan.selected.size+
            ", targetImages="+plan.selected.count { asset -> asset.occurrences.any { it.location.startsWith("目标消息") } }+
            ", historyImages="+plan.selected.count { asset -> asset.occurrences.all { !it.location.startsWith("目标消息") } }) },
        describeImages = services::describeImages,
        afterSent = { conversation, options -> services.compress(conversation.key, options) },
        sendScope = services.sendScope,
        reportFailure = { phase, error -> Log.e("QAI", "Reply failed phase=$phase\n${failureDetails(error)}") },
        reportCandidates = { generation, count -> Log.i("QAI", "Candidates ready generation=$generation count=$count") },
        reportMemoryWarning = { message -> Toast.makeText(activity.applicationContext, message, Toast.LENGTH_LONG).show() },
        onSendStarted = { dialog?.dismiss() },
        reportSendFailure = { message -> Toast.makeText(activity.applicationContext, message, Toast.LENGTH_LONG).show() },
        reportContext = { usage -> Log.i("QAI", "Context ready: history=" + usage.historyMessages + ", memory=" + usage.memoryTurns +
            ", recalled=" + usage.recalledTurns + ", reusedEvidence=" + usage.reusedEvidence + ", reusedReplies=" + usage.reusedReplies +
            ", summary=" + usage.hasSummary + ", chars=" + usage.promptChars + ", images=" + usage.selectedImages +
            ", referencedImages=" + usage.referencedImages + ", captionMode=" + usage.captionMode) },
    )
    private val disclosure = ReasoningDisclosure()
    private var dialog: ReplySheetDialog? = null
    private lateinit var host: ReplySheetHost
    private lateinit var roleTitle: TextView
    private lateinit var status: TextView
    private lateinit var reasoning: TextView
    private lateinit var reasoningSection: LinearLayout
    private lateinit var reasoningToggle: LinearLayout
    private lateinit var reasoningTitle: TextView
    private lateinit var reasoningChevron: ImageView
    private lateinit var reasoningScroll: NestedScrollView
    private lateinit var content: TextView
    private lateinit var candidates: LinearLayout
    private lateinit var answerArea: FrameLayout
    private lateinit var errorDetails: TextView
    private lateinit var emptyState: TextView
    private lateinit var primary: TextView
    private lateinit var insert: TextView
    private lateinit var retry: ImageButton
    private lateinit var settings: TextView
    private var renderedCandidates: List<String> = emptyList()
    private var renderedPhase: ReplyPhase? = null
    private var renderedAction: ReplyPrimaryAction? = null

    fun show() {
        host = ReplySheetHost(activity).apply { navigationColor = palette.surface }
        val sheet = buildView()
        val current = ReplySheetDialog(activity, host, sheet,
            onClosing = {
                TransitionManager.endTransitions(host)
                controller.stop()
                scope.cancel()
            },
        )
        dialog = current
        current.requestWindowFeature(Window.FEATURE_NO_TITLE)
        host.setOnClickListener { current.dismiss() }
        host.addView(sheet, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        ViewCompat.setOnApplyWindowInsetsListener(host) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top + dp(12), bars.right, maxOf(bars.bottom, ime.bottom))
            sheet.setPadding(sheet.paddingLeft, sheet.paddingTop, sheet.paddingRight,
                ReplySheetSpacing.bottomPadding(dp(12), bars.bottom, insets.isVisible(WindowInsetsCompat.Type.ime())))
            host.navigationInset = bars.bottom
            insets
        }
        current.setContentView(host)
        current.setOnDismissListener {
            controller.stop()
            scope.cancel()
        }
        current.window?.apply {
            setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
            addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setWindowAnimations(0) // Native view motion avoids resolving module animation IDs in QQ.
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
            WindowCompat.setDecorFitsSystemWindows(this, false)
            statusBarColor = Color.TRANSPARENT
            navigationBarColor = palette.surface
            if (Build.VERSION.SDK_INT >= 29) isNavigationBarContrastEnforced = false
            WindowInsetsControllerCompat(this, decorView).apply {
                isAppearanceLightNavigationBars = ColorUtils.calculateLuminance(palette.surface) > 0.5
                isAppearanceLightStatusBars = WindowInsetsControllerCompat(activity.window, activity.window.decorView).isAppearanceLightStatusBars
            }
        }
        current.show()
        current.window?.apply {
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            setGravity(Gravity.BOTTOM)
        }
        ViewCompat.requestApplyInsets(host)
        scope.launch { controller.state.collectLatest(::render) }
        startGeneration()
    }

    private fun buildView(): View {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            isFocusableInTouchMode = true
            if (Build.VERSION.SDK_INT >= 29) isForceDarkAllowed = false
            setPadding(dp(20), dp(10), dp(20), dp(12))
            background = GradientDrawable().apply {
                setColor(palette.surface)
                val radius = dp(16).toFloat()
                cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
            }
        }
        val handle = View(activity).apply {
            background = rounded(palette.border, 3)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        root.addView(handle, LinearLayout.LayoutParams(dp(40), dp(4)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(8)
        })
        val header = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            isBaselineAligned = false
        }
        roleTitle = label("", 17f, palette.text, bold = true).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            textAlignment = View.TEXT_ALIGNMENT_GRAVITY
            setSingleLine()
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
        }
        header.addView(roleTitle, LinearLayout.LayoutParams(0, -2, 1f))
        status = TextView(activity, null, 0).apply {
            text = "准备中"
            textSize = 12f
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            setTextColor(palette.secondaryText)
            gravity = Gravity.CENTER
            textAlignment = View.TEXT_ALIGNMENT_GRAVITY
            includeFontPadding = false
            setSingleLine()
            minimumHeight = dp(26)
            background = LayerDrawable(arrayOf(rounded(palette.card, 13))).apply {
                setPadding(0, 0, 0, 0)
            }
            setPadding(dp(8), dp(5), dp(8), dp(5))
        }
        header.addView(status, LinearLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.CENTER_VERTICAL
            marginStart = dp(8)
        })
        settings = action("设置", quiet = true).apply {
            setTextColor(stateColors(palette.accent, palette.secondaryText))
            contentDescription = "设置"
            setOnClickListener {
                controller.stop()
                try { SettingsLauncher.open(activity) }
                catch (e: Exception) { Toast.makeText(activity, e.message, Toast.LENGTH_LONG).show() }
            }
        }
        header.addView(settings, LinearLayout.LayoutParams(dp(48), -2).apply { marginStart = dp(4) })
        root.addView(header, LinearLayout.LayoutParams(-1, -2))

        val body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val scroll = NestedScrollView(activity).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
            addView(body, ViewGroup.LayoutParams(-1, -2))
        }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        reasoningSection = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(palette.card, 10)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            visibility = View.GONE
        }
        reasoningToggle = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(32)
            isFocusable = true
            background = ripple(rounded(Color.TRANSPARENT, 8), palette.accent, 8)
            setOnClickListener {
                disclosure.toggle()
                renderReasoning(animate = true)
            }
        }
        reasoningTitle = label("思考中…", 13f, palette.secondaryText, bold = true).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            textAlignment = View.TEXT_ALIGNMENT_GRAVITY
        }
        reasoningChevron = ImageView(activity).apply {
            setImageDrawable(ReplyIconDrawable(ReplyIcon.CHEVRON, palette.secondaryText))
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        reasoningToggle.addView(reasoningTitle, LinearLayout.LayoutParams(0, -2, 1f))
        reasoningToggle.addView(reasoningChevron, LinearLayout.LayoutParams(dp(16), dp(16)))
        reasoningSection.addView(reasoningToggle, LinearLayout.LayoutParams(-1, -2))
        fun reasoningBody() = label("", 13f, palette.secondaryText).apply {
            gravity = Gravity.START
            textAlignment = View.TEXT_ALIGNMENT_GRAVITY
            setLineSpacing(dp(1).toFloat(), 1f)
        }
        reasoning = reasoningBody().apply { setTextIsSelectable(true) }
        reasoningScroll = object : NestedScrollView(activity) {
            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                // The whole gesture belongs to this viewport, including drags beyond its edges.
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                return try {
                    super.dispatchTouchEvent(event)
                } finally {
                    if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                        parent?.requestDisallowInterceptTouchEvent(false)
                    }
                }
            }

            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val limit = minOf(dp(180), (resources.displayMetrics.heightPixels * 0.28f).toInt())
                val height = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) limit
                    else minOf(limit, MeasureSpec.getSize(heightMeasureSpec))
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.AT_MOST))
            }
        }.apply {
            // Neither unconsumed edge motion nor fling velocity should move the outer sheet.
            isNestedScrollingEnabled = false
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            visibility = View.GONE
            addView(reasoning, FrameLayout.LayoutParams(-1, -2))
        }
        reasoningSection.addView(reasoningScroll, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6); bottomMargin = dp(2) })
        body.addView(reasoningSection, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4); bottomMargin = dp(6) })

        val answer = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        errorDetails = label("", 14f, palette.error).apply {
            setTextIsSelectable(true)
            visibility = View.GONE
        }
        answer.addView(errorDetails, sectionParams())
        content = label("", 15f, palette.text).apply {
            background = rounded(palette.card, 8)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setLineSpacing(dp(3).toFloat(), 1f)
            setTextIsSelectable(true)
            visibility = View.GONE
        }
        answer.addView(content, LinearLayout.LayoutParams(-1, -2))
        candidates = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        answer.addView(candidates, LinearLayout.LayoutParams(-1, -2))
        emptyState = label("准备回复…", 14f, palette.secondaryText)
        answerArea = FrameLayout(activity).apply {
            addView(answer, FrameLayout.LayoutParams(-1, -2))
            addView(emptyState, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        }
        body.addView(answerArea, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })

        val actions = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL }
        retry = iconButton(ReplyIcon.RETRY, "重新生成").apply {
            setOnClickListener { startGeneration() }
            visibility = View.GONE
        }
        insert = action("插入").apply {
            textSize = 15f
            contentDescription = "插入 QQ 输入框"
            setOnClickListener { controller.insert() }
            visibility = View.GONE
        }
        primary = action("准备中").apply {
            textSize = 15f
            setOnClickListener { onPrimaryClick() }
        }
        actions.addView(retry, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(8) })
        actions.addView(insert, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        actions.addView(primary, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        root.requestFocus()
        return root
    }

    private fun onPrimaryClick() {
        when (controller.state.value.primaryAction()) {
            ReplyPrimaryAction.STOP -> controller.stop()
            ReplyPrimaryAction.SEND -> controller.send()
            ReplyPrimaryAction.RETRY -> startGeneration()
            else -> Unit
        }
    }

    private fun iconButton(icon: ReplyIcon, description: String) = ImageButton(activity, null, 0).apply {
        contentDescription = description
        tooltipText = description
        setImageDrawable(ReplyIconDrawable(icon, palette.onSecondary))
        imageTintList = stateColors(palette.onSecondary, palette.onSecondaryDisabled)
        scaleType = ImageView.ScaleType.FIT_CENTER
        setPadding(dp(12), dp(12), dp(12), dp(12))
        minimumWidth = dp(48)
        minimumHeight = dp(48)
        backgroundTintList = null
        stateListAnimator = null
        background = buttonBackground()
    }

    private fun startGeneration() {
        animateLayoutChange()
        disclosure.reset()
        reasoningScroll.scrollTo(0, 0)
        controller.start()
        renderReasoning()
    }

    private fun renderReasoning(state: ReplyState = controller.state.value, animate: Boolean = false) {
        val reasoningText = state.reasoning
        val thinking = state.reasoningPhase == ReasoningPhase.THINKING
        disclosure.update(thinking)
        val visible = disclosure.isVisible(reasoningText)
        val expanded = visible && disclosure.expanded
        val wasExpanded = reasoningScroll.isVisible
        val followTail = !reasoningScroll.canScrollVertically(1)
        if (reasoningSection.isVisible != visible || wasExpanded != expanded || animate) animateLayoutChange()
        reasoningSection.isVisible = visible
        val seconds = String.format(Locale.ROOT, "%.1f", state.reasoningDurationMillis / 1000.0)
        reasoningTitle.text = when (state.reasoningPhase) {
            ReasoningPhase.NONE, ReasoningPhase.THINKING -> "思考中…"
            ReasoningPhase.COMPLETED -> "已思考（用时 $seconds 秒）"
            ReasoningPhase.STOPPED -> "思考已停止（用时 $seconds 秒）"
            ReasoningPhase.FAILED -> "思考已中断（用时 $seconds 秒）"
        }
        reasoningToggle.contentDescription = if (expanded) "收起思考过程" else "展开思考过程"
        ViewCompat.setStateDescription(reasoningToggle, if (expanded) "已展开" else "已收起")
        reasoningScroll.visibility = if (expanded) View.VISIBLE else View.GONE
        if (wasExpanded != expanded || animate) {
            reasoningChevron.animate().cancel()
            val rotation = if (expanded) 180f else 0f
            if (ValueAnimator.areAnimatorsEnabled() && reasoningSection.isLaidOut) {
                reasoningChevron.animate().rotation(rotation).setDuration(180L).start()
            } else reasoningChevron.rotation = rotation
        }
        if (expanded) {
            val changed = reasoning.text.toString() != reasoningText
            if (changed) reasoning.text = reasoningText
            if (thinking && (!wasExpanded || (changed && followTail))) {
                reasoningScroll.doOnLayout {
                    if (disclosure.expanded && controller.state.value.reasoningPhase == ReasoningPhase.THINKING) {
                        reasoningScroll.scrollTo(0, reasoning.height)
                    }
                }
            } else if (!wasExpanded) {
                reasoningScroll.doOnLayout {
                    if (disclosure.expanded && controller.state.value.reasoningPhase != ReasoningPhase.THINKING) {
                        reasoningScroll.scrollTo(0, 0)
                    }
                }
            }
        }
    }

    private fun animateLayoutChange() {
        if (!host.isLaidOut || dialog?.isShowing != true || dialog?.isClosing == true || !ValueAnimator.areAnimatorsEnabled()) return
        TransitionManager.beginDelayedTransition(host, TransitionSet().apply {
            ordering = TransitionSet.ORDERING_TOGETHER
            duration = 220L
            interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
            addTransition(ChangeBounds())
            addTransition(Fade())
        })
    }

    private fun render(state: ReplyState) {
        if (state.phase == ReplyPhase.SENT || state.phase == ReplyPhase.INSERTED) {
            dialog?.dismiss()
            return
        }
        val phaseText = when (state.phase) {
            ReplyPhase.IDLE -> "准备中"
            ReplyPhase.PREPARING -> "正在读取选定消息和上下文…"
            ReplyPhase.GENERATING -> if (state.multiple) "正在生成候选回复…" else "正在生成回复…"
            ReplyPhase.READY -> if (state.selectedIndex == null) "请选择一条候选回复" else "已选择，可插入或发送"
            ReplyPhase.STOPPED -> if (state.canSubmit) "已停止，当前回复尚未完成" else "已停止，可重新生成"
            ReplyPhase.SENDING -> "正在等待 QQ 确认…"
            ReplyPhase.SENT -> "消息已提交"
            ReplyPhase.INSERTED -> "已插入输入框"
            ReplyPhase.SEND_UNCONFIRMED -> "发送结果未确认，请检查 QQ 聊天记录"
            ReplyPhase.ERROR -> when (state.failedPhase) {
                ReplyPhase.PREPARING -> "消息准备失败"
                ReplyPhase.SENDING -> "发送失败"
                else -> "生成失败"
            }
        }
        if (state.candidates != renderedCandidates || state.phase != renderedPhase) {
            animateLayoutChange()
        }
        renderedPhase = state.phase
        roleTitle.text = if (state.modelName.isBlank()) state.roleName else "${state.roleName}（${state.modelName}）"
        roleTitle.contentDescription = roleTitle.text
        roleTitle.isVisible = state.roleName.isNotBlank()
        status.text = when (state.phase) {
            ReplyPhase.IDLE, ReplyPhase.PREPARING -> "准备中"
            ReplyPhase.GENERATING -> "生成中"
            ReplyPhase.READY -> if (state.multiple) "${state.candidates.size} 条候选" else "已生成"
            ReplyPhase.STOPPED -> "已停止"
            ReplyPhase.SENDING -> "发送中"
            ReplyPhase.SENT -> "已提交"
            ReplyPhase.INSERTED -> "已插入"
            ReplyPhase.SEND_UNCONFIRMED -> "未确认"
            ReplyPhase.ERROR -> "失败"
        }
        status.doOnLayout {
            // Fit the background to the text's actual position without moving the text.
            val label = status
            val value = label.text.toString()
            val glyphs = Rect()
            label.paint.getTextBounds(value, 0, value.length, glyphs)
            val top = label.baseline + glyphs.top - dp(5)
            val bottom = label.baseline + glyphs.bottom + dp(5)
            val background = label.background as LayerDrawable
            background.setLayerInset(0, 0, top, 0, label.height - bottom)
            background.getDrawable(0).setBounds(0, top, label.width, bottom)
        }
        status.contentDescription = if (state.error == null) phaseText else phaseText + "：" + state.error
        status.setTextColor(when {
            state.error != null -> palette.error
            state.phase == ReplyPhase.READY -> palette.accent
            else -> palette.secondaryText
        })
        errorDetails.text = state.error.orEmpty()
        errorDetails.isVisible = state.error != null
        val working = state.phase in setOf(ReplyPhase.PREPARING, ReplyPhase.GENERATING)
        val sending = state.phase == ReplyPhase.SENDING
        renderReasoning(state)
        content.visibility = if (state.multiple || state.text.isBlank()) View.GONE else View.VISIBLE
        content.text = state.selectedReply.ifBlank { state.text }
        if (state.candidates != renderedCandidates) {
            renderedCandidates = state.candidates
            candidates.removeAllViews()
            if (state.multiple) state.candidates.forEachIndexed { index, value ->
                candidates.addView(candidate(index, value).apply {
                    setOnClickListener { controller.select(index) }
                }, LinearLayout.LayoutParams(-1, -2).apply { if (index > 0) topMargin = dp(8) })
            }
        }
        for (index in 0 until candidates.childCount) {
            candidates.getChildAt(index).apply {
                isSelected = index == state.selectedIndex
                isEnabled = state.phase == ReplyPhase.READY
                ViewCompat.setStateDescription(this, if (isSelected) "已选择" else "未选择")
            }
        }
        val hasCandidates = state.multiple && state.candidates.isNotEmpty()
        candidates.visibility = if (hasCandidates) View.VISIBLE else View.GONE
        val hasAnswer = hasCandidates || content.isVisible
        answerArea.minimumHeight = 0
        emptyState.isVisible = !working && !hasAnswer && state.error == null
        emptyState.text = if (state.phase == ReplyPhase.STOPPED) "已停止，可重新生成" else "正在准备回复…"
        val hasReplyActions = state.phase in setOf(ReplyPhase.READY, ReplyPhase.SENDING) ||
            (state.phase == ReplyPhase.STOPPED && state.canSubmit)
        retry.isVisible = hasReplyActions
        insert.isVisible = hasReplyActions
        insert.isEnabled = state.canSubmit
        val action = state.primaryAction()
        if (action != renderedAction) {
            renderedAction = action
            styleAction(primary, primary = action in setOf(ReplyPrimaryAction.SELECT, ReplyPrimaryAction.SEND, ReplyPrimaryAction.SENDING))
            if (action == ReplyPrimaryAction.STOP) primary.setTextColor(stateColors(palette.error, palette.onSecondaryDisabled))
        }
        primary.isVisible = action != ReplyPrimaryAction.NONE
        primary.text = action.label
        primary.isEnabled = action.enabled
        retry.isEnabled = !sending && !state.terminal
        settings.isEnabled = !sending
        listOf(settings, retry, insert).forEach { it.alpha = if (it.isEnabled) 1f else 0.4f }
    }

    private fun label(value: String, size: Float, color: Int, bold: Boolean = false) = TextView(activity).apply {
        text = value
        textSize = size
        setTextColor(color)
        typeface = if (bold) Typeface.create("sans-serif-medium", Typeface.NORMAL) else Typeface.create("sans-serif", Typeface.NORMAL)
        gravity = Gravity.CENTER
        textAlignment = View.TEXT_ALIGNMENT_CENTER
        includeFontPadding = false
    }

    private fun baseButton(label: String) = TextView(activity, null, 0).apply {
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = "android.widget.Button"
            }
        }
        text = label
        textSize = 14f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        isAllCaps = false
        isClickable = true
        isFocusable = true
        gravity = Gravity.CENTER
        textAlignment = View.TEXT_ALIGNMENT_CENTER
        includeFontPadding = false
        minimumHeight = dp(48)
        minHeight = dp(48)
        minimumWidth = 0
        minWidth = 0
        setPadding(dp(10), dp(12), dp(10), dp(12))
        backgroundTintList = null
        stateListAnimator = null
        elevation = 0f
    }

    private fun action(label: String, primary: Boolean = false, quiet: Boolean = false) = baseButton(label).apply {
        styleAction(this, primary, quiet)
    }

    private fun styleAction(button: TextView, primary: Boolean, quiet: Boolean = false) {
        val foreground = if (primary) palette.onPrimary else if (quiet) palette.secondaryText else palette.onSecondary
        val disabledText = if (primary) palette.onPrimaryDisabled else palette.onSecondaryDisabled
        button.setTextColor(stateColors(foreground, disabledText))
        button.background = buttonBackground(primary, quiet)
    }

    private fun buttonBackground(primary: Boolean = false, quiet: Boolean = false): Drawable {
        // Neutral surfaces follow the sheet theme without a pale accent fill or contrasting rim.
        val fill = if (primary) palette.primaryButton else if (quiet) Color.TRANSPARENT
            else ColorUtils.blendARGB(palette.surface, palette.text, 0.08f)
        val disabledFill = if (primary) palette.primaryDisabled else if (quiet) Color.TRANSPARENT
            else ColorUtils.blendARGB(palette.surface, palette.text, 0.04f)
        val states = StateListDrawable().apply {
            addState(intArrayOf(-android.R.attr.state_enabled), rounded(disabledFill, 8))
            addState(intArrayOf(), rounded(fill, 8))
        }
        val rippleColor = if (primary) palette.onPrimary else if (quiet) palette.secondaryText else palette.accent
        return ripple(states, rippleColor, 8)
    }

    private fun candidate(index: Int, value: String) = object : LinearLayout(activity) {
        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.className = "android.widget.RadioButton"
            info.isCheckable = true
            info.isChecked = isSelected
        }
    }.apply {
        orientation = LinearLayout.VERTICAL
        isClickable = true
        isFocusable = true
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(48)
        setPadding(dp(12), dp(8), dp(12), dp(8))
        contentDescription = "候选 ${index + 1}，$value"
        val states = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_selected), rounded(palette.card, 8, palette.accent, strokeWidth = 2))
            addState(intArrayOf(), rounded(palette.card, 8, palette.border))
        }
        background = ripple(states, palette.accent, 8)
        addView(label(value, 14.5f, palette.text).apply {
            setLineSpacing(dp(3).toFloat(), 1f)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(-1, -2))
    }

    private fun stateColors(enabled: Int, disabled: Int) = ColorStateList(
        arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()), intArrayOf(disabled, enabled),
    )
    private fun ripple(content: Drawable, color: Int, radius: Int) = RippleDrawable(
        ColorStateList.valueOf(ColorUtils.setAlphaComponent(color, 28)), content, rounded(Color.WHITE, radius),
    )
    private fun sectionParams() = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) }
    private fun rounded(color: Int, radius: Int, stroke: Int? = null, strokeWidth: Int = 1) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        if (stroke != null) setStroke(dp(strokeWidth), stroke)
    }
    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()
}
