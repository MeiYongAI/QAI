package io.github.meiyongai.qai.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.DialogInterface
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RelativeLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.WindowInsetsControllerCompat
import io.github.meiyongai.qai.R
import io.github.meiyongai.qai.data.settings.SettingsRepository
import io.github.meiyongai.qai.data.settings.ApiKeyConfig
import io.github.meiyongai.qai.data.memory.SessionMemory
import io.github.meiyongai.qai.data.memory.SessionMemoryManager
import io.github.meiyongai.qai.data.memory.SessionMemorySummaryItem
import io.github.meiyongai.qai.data.settings.Role
import io.github.meiyongai.qai.data.network.ModelCatalog
import io.github.meiyongai.qai.data.settings.PresetRegistry
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AiSettingsActivity : Activity() {

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob() + CoroutineExceptionHandler { _, error ->
        android.util.Log.e("QAI", "设置操作失败", error)
        Toast.makeText(this, "操作失败：${error.message}", Toast.LENGTH_LONG).show()
    })
    private lateinit var moduleContext: Context
    private var currentPreset: Int = PresetRegistry.DEEPSEEK

    // 视图组件引用
    private lateinit var rootView: View
    private lateinit var tvTitle: TextView
    private lateinit var btnClose: ImageView

    // 服务板块
    private lateinit var tvProviderValue: TextView
    private lateinit var tvBaseUrlValue: TextView
    private lateinit var tvApiKeyValue: TextView
    private lateinit var tvModelValue: TextView
    private lateinit var tvReasoningValue: TextView
    private lateinit var pbTest: ProgressBar
    private lateinit var tvTestStatus: TextView

    // 生成板块
    private lateinit var tvRoleValue: TextView
    private lateinit var tvTempValue: TextView
    private lateinit var sbTemp: SeekBar

    // 上下文板块
    private lateinit var tvContextCountValue: TextView
    private lateinit var sbContextCount: SeekBar
    private lateinit var switchExcludeImage: Switch
    private lateinit var switchExcludeEmoji: Switch
    private lateinit var switchExcludeCard: Switch
    private lateinit var switchExcludeVoice: Switch

    // 发送板块
    private lateinit var switchQuoteOnSend: Switch
    private lateinit var switchMultiChoice: Switch

    // 记忆与压缩板块
    private lateinit var switchSessionMemory: Switch
    private lateinit var switchContextCompress: Switch
    private lateinit var tvCompressThresholdValue: TextView
    private lateinit var tvCompressKeepTurnsValue: TextView

    // 视觉理解（图片反推模型）板块
    private lateinit var switchVisionCaption: Switch
    private lateinit var tvVisionBaseUrlValue: TextView
    private lateinit var tvVisionApiKeyValue: TextView
    private lateinit var tvVisionModelValue: TextView

    override fun attachBaseContext(newBase: Context) {
        moduleContext = newBase.createPackageContext("io.github.meiyongai.qai", 0)
        super.attachBaseContext(newBase)
    }

    override fun getResources(): Resources =
        if (::moduleContext.isInitialized) moduleContext.resources else super.getResources()

    override fun getClassLoader(): ClassLoader {
        return AiSettingsActivity::class.java.classLoader ?: super.getClassLoader()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        setTheme(android.R.style.Theme_DeviceDefault_Light_NoActionBar)
        super.onCreate(savedInstanceState)

        val inflater = LayoutInflater.from(moduleContext)
        rootView = inflater.inflate(R.layout.activity_ai_settings, null)
        setContentView(rootView)

        bindViews(rootView)
        applyTheme(isNightMode())
        try {
            currentPreset = SettingsRepository.getSelectedPreset(this)
            loadData()
        } catch (error: Exception) {
            val dialog = createThemedDialogBuilder().setTitle("QAI 配置读取失败")
                .setMessage(error.message)
                .setPositiveButton("关闭") { _, _ -> finish() }
                .setOnCancelListener { finish() }.create()
            showAndStylizeDialog(dialog)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }

    private fun isNightMode(): Boolean {
        val currentNightMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return currentNightMode == Configuration.UI_MODE_NIGHT_YES
    }

    private fun dp(dp: Int): Int {
        return (dp * resources.displayMetrics.density).toInt()
    }

    private fun getStatusBarHeight(): Int {
        val resourceId = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resourceId > 0) resources.getDimensionPixelSize(resourceId) else dp(24)
    }

    private fun applyTheme(isNight: Boolean) {
        // QUI 规范色彩体系：告别纯黑，采用柔和沉浸的深灰与通透浅色
        val colorPageBg = if (isNight) Color.parseColor("#191919") else Color.parseColor("#F5F6F8")
        val colorTopBarBg = if (isNight) Color.parseColor("#F0191919") else Color.parseColor("#F0F5F6F8")
        val colorCardBg = if (isNight) Color.parseColor("#242424") else Color.parseColor("#FFFFFF")
        val colorDivider = if (isNight) Color.parseColor("#0FFFFFFF") else Color.parseColor("#0A000000")
        val colorTitle = if (isNight) Color.parseColor("#EBEBF5") else Color.parseColor("#1A1A1A")
        val colorTextPrimary = if (isNight) Color.parseColor("#EBEBF5") else Color.parseColor("#1A1A1A")
        val colorTextSecondary = if (isNight) Color.parseColor("#8E8E93") else Color.parseColor("#8E8E93")
        val colorArrow = if (isNight) Color.parseColor("#636366") else Color.parseColor("#C7C7CC")
        val colorBrand = Color.parseColor("#0099FF")

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS)
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = colorPageBg
            var flags = View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                flags = if (!isNight) {
                    flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                } else {
                    flags and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                flags = if (!isNight) {
                    flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                } else {
                    flags and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
                }
            }
            window.decorView.systemUiVisibility = flags
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                window.isNavigationBarContrastEnforced = false
            }
        }

        rootView.setBackgroundColor(colorPageBg)

        // 顶栏沉浸式与半透明处理
        val statusBarHeight = getStatusBarHeight()
        rootView.findViewById<View>(R.id.statusBarPlaceholder)?.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, statusBarHeight)
        }
        val topBarContainer = rootView.findViewById<View>(R.id.topBarContainer)
        topBarContainer.setBackgroundColor(colorTopBarBg)
        tvTitle.setTextColor(colorTitle)
        btnClose.setColorFilter(colorTitle)
        rootView.findViewById<View>(R.id.topDivider).setBackgroundColor(colorDivider)

        // 内容滚动区域去除丑陋原生滚动条，并设置 paddingTop 为顶栏总高度以实现穿透滑动
        val topBarTotalHeight = statusBarHeight + dp(48)
        val scrollView = rootView.findViewById<ScrollView>(R.id.scrollView)
        scrollView.setPadding(0, topBarTotalHeight, 0, 0)
        scrollView.isVerticalScrollBarEnabled = false
        scrollView.overScrollMode = View.OVER_SCROLL_NEVER

        // 分组标题
        rootView.findViewById<TextView>(R.id.tvGroup1Title).setTextColor(colorTextSecondary)
        rootView.findViewById<TextView>(R.id.tvGroup2Title).setTextColor(colorTextSecondary)
        rootView.findViewById<TextView>(R.id.tvGroupContextTitle)?.setTextColor(colorTextSecondary)
        rootView.findViewById<TextView>(R.id.tvGroup3Title).setTextColor(colorTextSecondary)
        rootView.findViewById<TextView>(R.id.tvGroup4Title)?.setTextColor(colorTextSecondary)
        rootView.findViewById<TextView>(R.id.tvGroupVisionTitle)?.setTextColor(colorTextSecondary)

        // 卡片背景动态纯正着色 (标准 10dp 圆角)
        fun createCardDrawable(): GradientDrawable {
            return GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(colorCardBg)
            }
        }
        rootView.findViewById<View>(R.id.cardProvider).background = createCardDrawable()
        rootView.findViewById<View>(R.id.cardParams).background = createCardDrawable()
        rootView.findViewById<View>(R.id.cardContext)?.background = createCardDrawable()
        rootView.findViewById<View>(R.id.cardSend).background = createCardDrawable()
        rootView.findViewById<View>(R.id.cardMemory)?.background = createCardDrawable()
        rootView.findViewById<View>(R.id.cardVision)?.background = createCardDrawable()

        // 分割线着色
        val dividers = listOf(
            R.id.div1, R.id.div2, R.id.div3, R.id.div4, R.id.div5,
            R.id.divRoleTemp,
            R.id.divContext1, R.id.divContext2, R.id.divContext3, R.id.divContext4,
            R.id.divSend1,
            R.id.divMemory1, R.id.divMemory2, R.id.divMemory3, R.id.divMemory4,
            R.id.divVision1, R.id.divVision2, R.id.divVision3
        )
        dividers.forEach { id ->
            rootView.findViewById<View>(id)?.setBackgroundColor(colorDivider)
        }

        // 标签文字着色
        val labels = listOf(
            R.id.tvProviderLabel, R.id.tvBaseUrlLabel, R.id.tvApiKeyLabel, R.id.tvModelLabel,
            R.id.tvReasoningLabel, R.id.tvRoleLabel, R.id.tvTempLabel,
            R.id.tvContextCountLabel, R.id.tvExcludeImageLabel, R.id.tvExcludeEmojiLabel,
            R.id.tvExcludeCardLabel, R.id.tvExcludeVoiceLabel,
            R.id.tvQuoteOnSendLabel, R.id.tvMultiChoiceLabel,
            R.id.tvSessionMemoryLabel, R.id.tvContextCompressLabel,
            R.id.tvCompressThresholdLabel, R.id.tvCompressKeepTurnsLabel,
            R.id.tvManageSessionsLabel,
            R.id.tvVisionCaptionLabel, R.id.tvVisionBaseUrlLabel, R.id.tvVisionApiKeyLabel, R.id.tvVisionModelLabel
        )
        labels.forEach { id ->
            rootView.findViewById<TextView>(id)?.setTextColor(colorTextPrimary)
        }
        rootView.findViewById<TextView>(R.id.tvMultiChoiceDesc)?.setTextColor(colorTextSecondary)
        rootView.findViewById<TextView>(R.id.tvSessionMemoryDesc)?.setTextColor(colorTextSecondary)
        rootView.findViewById<TextView>(R.id.tvContextCompressDesc)?.setTextColor(colorTextSecondary)
        rootView.findViewById<TextView>(R.id.tvVisionCaptionDesc)?.setTextColor(colorTextSecondary)

        // 列表项向右箭头图标着色 (QUI 原生 tertiary 灰色阶)
        val arrows = listOf(
            R.id.ivProviderArrow, R.id.ivBaseUrlArrow, R.id.ivApiKeyArrow,
            R.id.ivModelArrow, R.id.ivReasoningArrow, R.id.ivTestArrow,
            R.id.ivRoleArrow, R.id.ivManageSessionsChevron,
            R.id.ivVisionBaseUrlArrow, R.id.ivVisionApiKeyArrow, R.id.ivVisionModelArrow
        )
        arrows.forEach { id ->
            rootView.findViewById<ImageView>(id)?.setColorFilter(colorArrow)
        }

        // 条目当前值着色
        tvProviderValue.setTextColor(colorTextSecondary)
        tvBaseUrlValue.setTextColor(colorTextSecondary)
        tvApiKeyValue.setTextColor(colorTextSecondary)
        tvModelValue.setTextColor(colorTextSecondary)
        tvReasoningValue.setTextColor(colorTextSecondary)
        tvRoleValue.setTextColor(colorTextSecondary)
        tvTempValue.setTextColor(colorTextSecondary)
        tvContextCountValue.setTextColor(colorTextSecondary)
        tvCompressThresholdValue.setTextColor(colorTextSecondary)
        tvCompressKeepTurnsValue.setTextColor(colorTextSecondary)
        tvVisionBaseUrlValue.setTextColor(colorTextSecondary)
        tvVisionApiKeyValue.setTextColor(colorTextSecondary)
        tvVisionModelValue.setTextColor(colorTextSecondary)

        // 测试链接文字
        rootView.findViewById<TextView>(R.id.tvTestLabel)?.setTextColor(colorTextPrimary)

        // Switch 胶囊开关动态设置原生轨道与滑块
        fun createSwitchTrackDrawable(): android.graphics.drawable.StateListDrawable {
            val checked = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(13).toFloat()
                setColor(colorBrand)
                setSize(dp(47), dp(26))
            }
            val unchecked = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(13).toFloat()
                setColor(if (isNight) Color.parseColor("#39393D") else Color.parseColor("#E9E9EB"))
                setSize(dp(47), dp(26))
            }
            return android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_checked), checked)
                addState(intArrayOf(), unchecked)
            }
        }

        listOf(
            switchExcludeImage, switchExcludeEmoji, switchExcludeCard,
            switchExcludeVoice, switchQuoteOnSend, switchMultiChoice,
            switchSessionMemory, switchContextCompress, switchVisionCaption
        ).forEach { sw ->
            sw.trackTintList = null
            sw.trackDrawable = createSwitchTrackDrawable()
        }

        // SeekBar 滑动条着色与防切割圆球柄定制
        val brandColorList = ColorStateList.valueOf(colorBrand)
        sbTemp.progressTintList = brandColorList
        sbContextCount.progressTintList = brandColorList

        fun createThumbDrawable(): GradientDrawable {
            return GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setSize(dp(18), dp(18))
                setColor(Color.WHITE)
                setStroke(dp(3), colorBrand)
            }
        }
        sbTemp.thumb = createThumbDrawable()
        sbTemp.splitTrack = false
        sbContextCount.thumb = createThumbDrawable()
        sbContextCount.splitTrack = false
    }

    private fun bindViews(root: View) {
        tvTitle = root.findViewById(R.id.tvTitle)
        btnClose = root.findViewById(R.id.btnClose)

        tvProviderValue = root.findViewById(R.id.tvProviderValue)
        tvBaseUrlValue = root.findViewById(R.id.tvBaseUrlValue)
        tvApiKeyValue = root.findViewById(R.id.tvApiKeyValue)
        tvModelValue = root.findViewById(R.id.tvModelValue)
        tvReasoningValue = root.findViewById(R.id.tvReasoningValue)
        pbTest = root.findViewById(R.id.pbTest)
        tvTestStatus = root.findViewById(R.id.tvTestStatus)

        tvRoleValue = root.findViewById(R.id.tvRoleValue)
        tvTempValue = root.findViewById(R.id.tvTempValue)
        sbTemp = root.findViewById(R.id.sbTemp)

        tvContextCountValue = root.findViewById(R.id.tvContextCountValue)
        sbContextCount = root.findViewById(R.id.sbContextCount)
        switchExcludeImage = root.findViewById(R.id.switchExcludeImage)
        switchExcludeEmoji = root.findViewById(R.id.switchExcludeEmoji)
        switchExcludeCard = root.findViewById(R.id.switchExcludeCard)
        switchExcludeVoice = root.findViewById(R.id.switchExcludeVoice)

        // 顶栏返回
        btnClose.setOnClickListener {
            finish()
        }

        // 温度 SeekBar 直接内嵌调节，步长 0.1，共 20 档
        sbTemp.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val temp = progress / 10.0f
                tvTempValue.text = String.format(Locale.US, "%.1f", temp)
                if (fromUser) {
                    SettingsRepository.setTemperature(this@AiSettingsActivity, temp)
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                val temp = (seekBar?.progress ?: 7) / 10.0f
                SettingsRepository.setTemperature(this@AiSettingsActivity, temp)
            }
        })

        // 上下文条数 SeekBar 调节（0-1000 条，0 为关闭）
        sbContextCount.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                tvContextCountValue.text = if (progress == 0) "已关闭" else "$progress 条"
                if (fromUser) {
                    SettingsRepository.setContextCount(this@AiSettingsActivity, progress)
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                val progress = seekBar?.progress ?: SettingsRepository.DEFAULT_CONTEXT_COUNT
                SettingsRepository.setContextCount(this@AiSettingsActivity, progress)
            }
        })

        // 支持点击上下文标签或条数值直接输入精准数值（0~1000）
        tvContextCountValue.setOnClickListener {
            showContextCountInputDialog()
        }
        root.findViewById<View>(R.id.tvContextCountLabel)?.setOnClickListener {
            showContextCountInputDialog()
        }

        // 排除项开关事件绑定
        switchExcludeImage.setOnCheckedChangeListener { _, isChecked ->
            SettingsRepository.setExcludeImage(this, isChecked)
        }
        root.findViewById<View>(R.id.itemExcludeImage).setOnClickListener {
            switchExcludeImage.toggle()
        }

        switchExcludeEmoji.setOnCheckedChangeListener { _, isChecked ->
            SettingsRepository.setExcludeEmoji(this, isChecked)
        }
        root.findViewById<View>(R.id.itemExcludeEmoji).setOnClickListener {
            switchExcludeEmoji.toggle()
        }

        switchExcludeCard.setOnCheckedChangeListener { _, isChecked ->
            SettingsRepository.setExcludeCard(this, isChecked)
        }
        root.findViewById<View>(R.id.itemExcludeCard).setOnClickListener {
            switchExcludeCard.toggle()
        }

        switchExcludeVoice.setOnCheckedChangeListener { _, isChecked ->
            SettingsRepository.setExcludeVoice(this, isChecked)
        }
        root.findViewById<View>(R.id.itemExcludeVoice).setOnClickListener {
            switchExcludeVoice.toggle()
        }

        // 服务商选择
        root.findViewById<View>(R.id.itemProvider).setOnClickListener {
            showProviderPicker()
        }

        // 接口地址修改
        root.findViewById<View>(R.id.itemBaseUrl).setOnClickListener {
            showBaseUrlDialog()
        }

        // API 密钥修改
        root.findViewById<View>(R.id.itemApiKey).setOnClickListener {
            showApiKeyDialog()
        }

        // 模型选择与拉取（合并项）
        root.findViewById<View>(R.id.itemModel).setOnClickListener {
            showModelPicker()
        }

        // 推理强度调节
        root.findViewById<View>(R.id.itemReasoning).setOnClickListener {
            showReasoningPicker()
        }

        // 测试链接
        root.findViewById<View>(R.id.itemTest).setOnClickListener {
            testApiConnection()
        }

        // 角色管理选择
        root.findViewById<View>(R.id.itemRole).setOnClickListener {
            showRoleSelectorDialog()
        }

        // 引用发送开关
        switchQuoteOnSend = root.findViewById(R.id.switchQuoteOnSend)
        switchQuoteOnSend.setOnCheckedChangeListener { _, isChecked ->
            SettingsRepository.setQuoteOnSend(this, isChecked)
        }
        root.findViewById<View>(R.id.itemQuoteOnSend).setOnClickListener {
            switchQuoteOnSend.toggle()
        }

        // 多项候选回复开关
        switchMultiChoice = root.findViewById(R.id.switchMultiChoice)
        switchMultiChoice.setOnCheckedChangeListener { _, isChecked ->
            SettingsRepository.setMultiChoiceEnabled(this, isChecked)
        }
        root.findViewById<View>(R.id.itemMultiChoice).setOnClickListener {
            switchMultiChoice.toggle()
        }

        // 记忆与压缩组件绑定
        switchSessionMemory = root.findViewById(R.id.switchSessionMemory)
        switchSessionMemory.setOnCheckedChangeListener { _, isChecked ->
            SettingsRepository.setSessionMemoryEnabled(this, isChecked)
        }
        root.findViewById<View>(R.id.itemSessionMemory).setOnClickListener {
            switchSessionMemory.toggle()
        }

        switchContextCompress = root.findViewById(R.id.switchContextCompress)
        switchContextCompress.setOnCheckedChangeListener { _, isChecked ->
            SettingsRepository.setContextCompressEnabled(this, isChecked)
        }
        root.findViewById<View>(R.id.itemContextCompress).setOnClickListener {
            switchContextCompress.toggle()
        }

        tvCompressThresholdValue = root.findViewById(R.id.tvCompressThresholdValue)
        root.findViewById<View>(R.id.itemCompressThreshold).setOnClickListener {
            showCompressThresholdPicker()
        }

        tvCompressKeepTurnsValue = root.findViewById(R.id.tvCompressKeepTurnsValue)
        root.findViewById<View>(R.id.itemCompressKeepTurns).setOnClickListener {
            showCompressKeepTurnsPicker()
        }

        root.findViewById<View>(R.id.itemManageSessions).setOnClickListener {
            showSessionManagerDialog()
        }

        // 视觉理解（图片反推模型）组件绑定
        switchVisionCaption = root.findViewById(R.id.switchVisionCaption)
        switchVisionCaption.setOnCheckedChangeListener { _, isChecked ->
            SettingsRepository.setVisionCaptionEnabled(this, isChecked)
        }
        root.findViewById<View>(R.id.itemVisionCaption).setOnClickListener {
            switchVisionCaption.toggle()
        }

        tvVisionBaseUrlValue = root.findViewById(R.id.tvVisionBaseUrlValue)
        root.findViewById<View>(R.id.itemVisionBaseUrl).setOnClickListener {
            showVisionBaseUrlDialog()
        }

        tvVisionApiKeyValue = root.findViewById(R.id.tvVisionApiKeyValue)
        root.findViewById<View>(R.id.itemVisionApiKey).setOnClickListener {
            showVisionApiKeyDialog()
        }

        tvVisionModelValue = root.findViewById(R.id.tvVisionModelValue)
        root.findViewById<View>(R.id.itemVisionModel).setOnClickListener {
            showVisionModelDialog()
        }
    }

    private fun loadData() {
        val names = resources.getStringArray(R.array.provider_names)
        val custom = if (currentPreset == PresetRegistry.CUSTOM) SettingsRepository.getCustomEndpoint(this) else null
        tvProviderValue.text = custom?.let { "自定义 · " + it.name } ?: names.getOrNull(currentPreset) ?: "自定义接口"
        tvBaseUrlValue.text = SettingsRepository.getEffectiveBaseUrl(this, currentPreset).ifBlank { "未添加自定义接口" }

        tvApiKeyValue.text = keySummary(SettingsRepository.getApiKeys(this, currentPreset), "未配置")

        val model = SettingsRepository.getModel(this, currentPreset)
        tvModelValue.text = if (model.isBlank()) "点击选择模型" else model

        val effort = SettingsRepository.getReasoningEffort(this)
        tvReasoningValue.text = getReasoningTitle(effort)

        val role = SettingsRepository.getSelectedRole(this)
        tvRoleValue.text = role.name

        val temp = SettingsRepository.getTemperature(this)
        tvTempValue.text = String.format(Locale.US, "%.1f", temp)
        sbTemp.progress = (temp * 10).roundToInt().coerceIn(0, 20)

        val contextCount = SettingsRepository.getContextCount(this)
        tvContextCountValue.text = if (contextCount == 0) "已关闭" else "$contextCount 条"
        sbContextCount.progress = contextCount

        switchExcludeImage.isChecked = SettingsRepository.isExcludeImage(this)
        switchExcludeEmoji.isChecked = SettingsRepository.isExcludeEmoji(this)
        switchExcludeCard.isChecked = SettingsRepository.isExcludeCard(this)
        switchExcludeVoice.isChecked = SettingsRepository.isExcludeVoice(this)

        switchQuoteOnSend.isChecked = SettingsRepository.isQuoteOnSend(this)
        switchMultiChoice.isChecked = SettingsRepository.isMultiChoiceEnabled(this)

        switchSessionMemory.isChecked = SettingsRepository.isSessionMemoryEnabled(this)
        switchContextCompress.isChecked = SettingsRepository.isContextCompressEnabled(this)
        val threshold = SettingsRepository.getContextCompressThreshold(this)
        tvCompressThresholdValue.text = "$threshold 字符"
        val keepTurns = SettingsRepository.getContextCompressKeepTurns(this)
        tvCompressKeepTurnsValue.text = "$keepTurns 轮"

        switchVisionCaption.isChecked = SettingsRepository.isVisionCaptionEnabled(this)
        val vBaseUrl = SettingsRepository.getVisionBaseUrl(this)
        tvVisionBaseUrlValue.text = if (vBaseUrl.isBlank()) "继承主接口地址" else vBaseUrl
        tvVisionApiKeyValue.text = keySummary(SettingsRepository.getVisionApiKeys(this), "继承主接口密钥")
        val vModel = SettingsRepository.getVisionModel(this)
        tvVisionModelValue.text = if (vModel.isBlank()) "继承主接口模型" else vModel
    }

    private fun getReasoningTitle(effort: Int): String {
        return when (effort) {
            SettingsRepository.REASONING_LOW -> "低"
            SettingsRepository.REASONING_MEDIUM -> "中"
            SettingsRepository.REASONING_HIGH -> "高"
            else -> "关闭"
        }
    }

    private fun maskApiKey(key: String): String {
        return if (key.length <= 8) "••••••••" else "${key.take(4)}••••••••${key.takeLast(4)}"
    }

    // 创建与界面卡片严格同色、同风格的 Dialog Builder
    private fun createThemedDialogBuilder(): AlertDialog.Builder {
        val isNight = isNightMode()
        val themeRes = if (isNight) {
            android.R.style.Theme_DeviceDefault_Dialog_Alert
        } else {
            android.R.style.Theme_DeviceDefault_Light_Dialog_Alert
        }
        return AlertDialog.Builder(this, themeRes)
    }

    // All floating settings dialogs share the owner's system bars and the same card styling.
    private fun showAndStylizeDialog(dialog: AlertDialog) {
        val isNight = isNightMode()
        val cardColor = if (isNight) Color.parseColor("#242424") else Color.parseColor("#FFFFFF")
        val bgDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(14).toFloat()
            setColor(cardColor)
        }

        dialog.show()
        val ownerWindow = window
        dialog.window?.apply {
            setBackgroundDrawable(bgDrawable)
            addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS or
                WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION)
            statusBarColor = ownerWindow.statusBarColor
            navigationBarColor = ownerWindow.navigationBarColor
            if (Build.VERSION.SDK_INT >= 28) navigationBarDividerColor = ownerWindow.navigationBarDividerColor
            if (Build.VERSION.SDK_INT >= 29) {
                isStatusBarContrastEnforced = false
                isNavigationBarContrastEnforced = false
            }
            val ownerBars = WindowInsetsControllerCompat(ownerWindow, ownerWindow.decorView)
            WindowInsetsControllerCompat(this, decorView).apply {
                isAppearanceLightStatusBars = ownerBars.isAppearanceLightStatusBars
                isAppearanceLightNavigationBars = ownerBars.isAppearanceLightNavigationBars
            }
        }

        val accentColor = if (isNight) Color.parseColor("#38ACFF") else Color.parseColor("#0099FF")
        val cancelColor = if (isNight) Color.parseColor("#98989F") else Color.parseColor("#8E8E93")
        dialog.getButton(DialogInterface.BUTTON_POSITIVE)?.setTextColor(accentColor)
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE)?.setTextColor(cancelColor)
        dialog.getButton(DialogInterface.BUTTON_NEUTRAL)?.setTextColor(accentColor)
    }

    // 1. 服务商选择抽屉
    private fun showProviderPicker() {
        val names: Array<CharSequence> = resources.getStringArray(R.array.provider_names)
            .map { it as CharSequence }.toTypedArray()

        val dialog = createThemedDialogBuilder()
            .setTitle("选择服务商")
            .setSingleChoiceItems(names, currentPreset, DialogInterface.OnClickListener { d, which ->
                if (which != currentPreset) {
                    currentPreset = which
                    SettingsRepository.setSelectedPreset(this, currentPreset)
                    loadData()
                }
                d.dismiss()
                if (which == PresetRegistry.CUSTOM) showCustomEndpointManager()
            })
            .setNegativeButton("取消", null)
            .create()

        showAndStylizeDialog(dialog)
    }

    // 2. 接口地址修改
    private fun showBaseUrlDialog() {
        if (currentPreset != PresetRegistry.CUSTOM) {
            val names = resources.getStringArray(R.array.provider_names)
            val providerName = names.getOrNull(currentPreset) ?: "当前服务商"
            val defaultUrl = PresetRegistry.getPresetBaseUrl(currentPreset)
            val dialog = createThemedDialogBuilder()
                .setTitle("接口地址")
                .setMessage("当前服务商 [${providerName}] 使用官方默认接口：\n\n${defaultUrl}\n\n如需自定义接口地址，请在服务商中切换为「自定义接口」。")
                .setPositiveButton("我知道了", null)
                .create()
            showAndStylizeDialog(dialog)
            return
        }

        showCustomEndpointManager()
    }

    private fun showCustomEndpointManager() {
        val isNight = isNightMode()
        val colorText = if (isNight) Color.parseColor("#EBEBF5") else Color.parseColor("#1F1F1F")
        val colorHint = if (isNight) Color.parseColor("#98989F") else Color.parseColor("#8E8E93")
        val colorAccent = if (isNight) Color.parseColor("#38ACFF") else Color.parseColor("#0099FF")
        val builder = createThemedDialogBuilder()
        val dialogContext = builder.context
        val rows = LinearLayout(dialogContext).apply { orientation = LinearLayout.VERTICAL }
        val list = ScrollView(dialogContext).apply { addView(rows) }
        fun field(label: String, type: Int) = EditText(dialogContext).apply {
            hint = label
            inputType = type
            setSingleLine()
            setTextColor(colorText)
            setHintTextColor(colorHint)
            minHeight = dp(48)
        }
        val nameInput = field("接口名称", InputType.TYPE_CLASS_TEXT)
        val urlInput = field("接口地址，例如 https://example.com/v1", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val container = LinearLayout(dialogContext).apply {
            orientation = LinearLayout.VERTICAL
            isFocusableInTouchMode = true
            setPadding(dp(16), dp(4), dp(16), dp(4))
            addView(list)
            addView(nameInput, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
            addView(urlInput)
        }
        val dialog = builder.setTitle("自定义接口").setView(container)
            .setPositiveButton("添加", null)
            .setNeutralButton("取消编辑", null)
            .setNegativeButton("完成", null)
            .create()
        var editingId: String? = null

        fun edit(id: String?) {
            val profile = id?.let { SettingsRepository.getCustomEndpoint(this, it) }
            editingId = id
            nameInput.error = null
            urlInput.error = null
            nameInput.setText(profile?.name.orEmpty())
            urlInput.setText(profile?.baseUrl.orEmpty())
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).text = if (id == null) "添加" else "保存"
            dialog.getButton(DialogInterface.BUTTON_NEUTRAL).visibility = if (id == null) View.GONE else View.VISIBLE
            if (id != null) { nameInput.requestFocus(); nameInput.setSelection(nameInput.text.length) }
            else container.requestFocus()
        }

        fun action(label: String, description: String, onClick: () -> Unit) = TextView(dialogContext).apply {
            text = label
            contentDescription = description
            textSize = 13f
            gravity = Gravity.CENTER
            includeFontPadding = false
            isFocusable = true
            setTextColor(colorAccent)
            val attributes = dialogContext.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
            background = attributes.getDrawable(0)
            attributes.recycle()
            setOnClickListener { onClick() }
        }

        fun render() {
            val config = SettingsRepository.getCustomEndpoints(this)
            dialog.setTitle("自定义接口（" + config.items.size + " 项）")
            rows.removeAllViews()
            list.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                dp(config.items.size.coerceIn(1, 3) * 64))
            if (config.items.isEmpty()) rows.addView(TextView(dialogContext).apply {
                text = "暂无接口，在下方直接添加"
                setTextColor(colorHint)
                textSize = 14f
                gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(64)))
            config.items.forEach { profile ->
                val row = LinearLayout(dialogContext).apply { gravity = Gravity.CENTER_VERTICAL }
                row.addView(RadioButton(dialogContext).apply {
                    text = profile.name + "\n" + profile.baseUrl
                    textSize = 13f
                    setTextColor(colorText)
                    buttonTintList = ColorStateList.valueOf(colorAccent)
                    isChecked = profile.id == config.selectedId
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    gravity = Gravity.CENTER_VERTICAL
                    setOnClickListener {
                        SettingsRepository.selectCustomEndpoint(this@AiSettingsActivity, profile.id)
                        loadData()
                        render()
                    }
                }, LinearLayout.LayoutParams(0, dp(64), 1f))
                row.addView(action("编辑", "编辑" + profile.name) { edit(profile.id) }, LinearLayout.LayoutParams(dp(48), dp(48)))
                row.addView(action("删除", "删除" + profile.name) {
                    SettingsRepository.removeCustomEndpoint(this, profile.id)
                    if (editingId == profile.id) edit(null)
                    loadData()
                    render()
                }, LinearLayout.LayoutParams(dp(48), dp(48)))
                rows.addView(row)
            }
        }
        showAndStylizeDialog(dialog)
        dialog.getButton(DialogInterface.BUTTON_NEUTRAL).setOnClickListener { edit(null) }
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            try {
                require(nameInput.text.isNotBlank()) { "请输入接口名称" }
                val id = editingId
                if (id == null) SettingsRepository.addCustomEndpoint(this, nameInput.text.toString(), urlInput.text.toString())
                else SettingsRepository.editCustomEndpoint(this, id, nameInput.text.toString(), urlInput.text.toString())
                loadData()
                edit(null)
                render()
            } catch (error: IllegalArgumentException) {
                if (nameInput.text.isBlank()) nameInput.error = error.message else urlInput.error = error.message
            }
        }
        edit(null)
        render()
    }

    // 3. Each provider owns a saved key list and one explicit active selection.
    private fun showApiKeyDialog() {
        showApiKeyManager(vision = false)
    }

    private fun keySummary(config: ApiKeyConfig, emptyText: String): String =
        if (config.keys.isEmpty()) emptyText else "${config.keys.size} 条 · ${maskApiKey(config.activeKey)}"

    private fun readKeyConfig(vision: Boolean, preset: Int, customId: String?): ApiKeyConfig =
        if (vision) SettingsRepository.getVisionApiKeys(this) else SettingsRepository.getApiKeys(this, preset, customId)

    private fun saveKeyConfig(vision: Boolean, preset: Int, config: ApiKeyConfig, customId: String?) {
        if (vision) SettingsRepository.setVisionApiKeys(this, config) else SettingsRepository.setApiKeys(this, preset, config, customId)
        loadData()
    }

    private fun showApiKeyManager(vision: Boolean, preset: Int = currentPreset) {
        val customId = if (!vision && preset == PresetRegistry.CUSTOM) SettingsRepository.getSelectedCustomEndpointId(this) else null
        if (!vision && preset == PresetRegistry.CUSTOM && customId == null) {
            showCustomEndpointManager()
            return
        }
        val isNight = isNightMode()
        val colorText = if (isNight) Color.parseColor("#EBEBF5") else Color.parseColor("#1F1F1F")
        val colorHint = if (isNight) Color.parseColor("#98989F") else Color.parseColor("#8E8E93")
        val colorAccent = if (isNight) Color.parseColor("#38ACFF") else Color.parseColor("#0099FF")
        val title = if (vision) "视觉 API 密钥" else "API 密钥"
        val builder = createThemedDialogBuilder()
        val dialogContext = builder.context
        val rows = LinearLayout(dialogContext).apply { orientation = LinearLayout.VERTICAL }
        val list = ScrollView(dialogContext).apply {
            isFillViewport = false
            addView(rows)
        }
        val input = EditText(dialogContext).apply {
            hint = "每次添加一条完整密钥"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine()
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            setTextColor(colorText)
            setHintTextColor(colorHint)
            minHeight = dp(48)
        }
        val container = LinearLayout(dialogContext).apply {
            orientation = LinearLayout.VERTICAL
            isFocusableInTouchMode = true
            setPadding(dp(16), dp(4), dp(16), dp(4))
            addView(list)
            addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        }
        val dialog = builder.setTitle(title)
            .setView(container)
            .setPositiveButton("添加", null)
            .setNeutralButton("取消编辑", null)
            .setNegativeButton("完成", null)
            .create()
        var editingKey: String? = null

        fun edit(key: String?) {
            editingKey = key
            input.error = null
            input.setText(key.orEmpty())
            input.hint = if (key == null) "每次添加一条完整密钥" else "修改这条密钥"
            input.setSelection(input.text.length)
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).text = if (key == null) "添加" else "保存"
            dialog.getButton(DialogInterface.BUTTON_NEUTRAL).visibility = if (key == null) View.GONE else View.VISIBLE
            if (key != null) input.requestFocus() else container.requestFocus()
        }

        fun action(label: String, description: String, onClick: () -> Unit): TextView = TextView(dialogContext).apply {
            text = label
            contentDescription = description
            textSize = 13f
            gravity = Gravity.CENTER
            includeFontPadding = false
            isFocusable = true
            setTextColor(colorAccent)
            val attributes = dialogContext.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
            background = attributes.getDrawable(0)
            attributes.recycle()
            setOnClickListener { onClick() }
        }

        fun renderKeys() {
            val config = readKeyConfig(vision, preset, customId)
            dialog.setTitle(title + "（" + config.keys.size + " 条）")
            rows.removeAllViews()
            list.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                dp(config.keys.size.coerceIn(1, 4) * 48))
            if (config.keys.isEmpty()) {
                rows.addView(TextView(dialogContext).apply {
                    text = if (vision) "暂无独立密钥，继承主接口密钥" else "暂无密钥，在下方直接添加"
                    setTextColor(colorHint)
                    gravity = Gravity.CENTER
                    textSize = 14f
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)))
            }
            config.keys.forEachIndexed { index, key ->
                val name = "密钥 " + (index + 1)
                val row = LinearLayout(dialogContext).apply { gravity = Gravity.CENTER_VERTICAL }
                row.addView(RadioButton(dialogContext).apply {
                    text = name + " · " + maskApiKey(key)
                    textSize = 13f
                    setTextColor(colorText)
                    buttonTintList = ColorStateList.valueOf(colorAccent)
                    isChecked = index == config.selectedIndex
                    setSingleLine()
                    ellipsize = TextUtils.TruncateAt.END
                    gravity = Gravity.CENTER_VERTICAL
                    setOnClickListener {
                        val current = readKeyConfig(vision, preset, customId)
                        val selected = current.keys.indexOf(key)
                        if (selected >= 0) saveKeyConfig(vision, preset, current.select(selected), customId)
                        renderKeys()
                    }
                }, LinearLayout.LayoutParams(0, dp(48), 1f))
                row.addView(action("编辑", "编辑" + name) { edit(key) }, LinearLayout.LayoutParams(dp(48), dp(48)))
                row.addView(action("删除", "删除" + name) {
                    val current = readKeyConfig(vision, preset, customId)
                    val selected = current.keys.indexOf(key)
                    if (selected >= 0) saveKeyConfig(vision, preset, current.remove(selected), customId)
                    if (editingKey == key) edit(null)
                    renderKeys()
                }, LinearLayout.LayoutParams(dp(48), dp(48)))
                rows.addView(row)
            }
        }

        showAndStylizeDialog(dialog)
        dialog.getButton(DialogInterface.BUTTON_NEUTRAL).setOnClickListener { edit(null) }
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            try {
                val current = readKeyConfig(vision, preset, customId)
                val original = editingKey
                val updated = if (original == null) current.add(input.text.toString())
                    else current.update(current.keys.indexOf(original), input.text.toString())
                saveKeyConfig(vision, preset, updated, customId)
                edit(null)
                renderKeys()
            } catch (error: IllegalArgumentException) {
                input.error = error.message
            }
        }
        edit(null)
        renderKeys()
    }

    private fun showVisionBaseUrlDialog() {
        val isNight = isNightMode()
        val currentUrl = SettingsRepository.getVisionBaseUrl(this)
        val input = EditText(this).apply {
            hint = "留空则继承主接口地址"
            setText(currentUrl)
            setSelection(text.length)
            inputType = InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_CLASS_TEXT
            setTextColor(if (isNight) Color.parseColor("#EBEBF5") else Color.parseColor("#1F1F1F"))
            setHintTextColor(if (isNight) Color.parseColor("#636366") else Color.parseColor("#BCBCC0"))
            setPadding(48, 36, 48, 36)
        }

        val dialog = createThemedDialogBuilder()
            .setTitle("视觉接口地址")
            .setMessage("指定独立的视觉接口地址。若留空，则自动继承主接口地址。")
            .setView(input)
            .setPositiveButton("确定") { _, _ ->
                val newUrl = input.text.toString().trim()
                SettingsRepository.setVisionBaseUrl(this, newUrl)
                tvVisionBaseUrlValue.text = if (newUrl.isBlank()) "继承主接口地址" else newUrl
            }
            .setNegativeButton("取消", null)
            .create()

        showAndStylizeDialog(dialog)
    }

    private fun showVisionApiKeyDialog() {
        showApiKeyManager(vision = true)
    }

    private fun showVisionModelDialog() {
        val isNight = isNightMode()
        val currentModel = SettingsRepository.getVisionModel(this)
        val input = EditText(this).apply {
            hint = "留空则继承主接口模型"
            setText(currentModel)
            setSelection(text.length)
            inputType = InputType.TYPE_CLASS_TEXT
            setTextColor(if (isNight) Color.parseColor("#EBEBF5") else Color.parseColor("#1F1F1F"))
            setHintTextColor(if (isNight) Color.parseColor("#636366") else Color.parseColor("#BCBCC0"))
            setPadding(48, 36, 48, 36)
        }

        val dialog = createThemedDialogBuilder()
            .setTitle("视觉模型")
            .setMessage("指定独立的视觉模型。若留空，则自动继承主接口模型。")
            .setView(input)
            .setPositiveButton("确定") { _, _ ->
                val newModel = input.text.toString().trim()
                SettingsRepository.setVisionModel(this, newModel)
                tvVisionModelValue.text = if (newModel.isBlank()) "继承主接口模型" else newModel
            }
            .setNegativeButton("取消", null)
            .create()

        showAndStylizeDialog(dialog)
    }

    // 4. 模型选择与拉取 (底部抽屉：明确显示服务端拉取结果、实时搜索与自定义模型输入)
    private fun showModelPicker() {
        if (currentPreset == PresetRegistry.CUSTOM && SettingsRepository.getSelectedCustomEndpointId(this) == null) {
            showCustomEndpointManager()
            return
        }
        AiModelPicker.show(this, currentPreset) { loadData() }
    }

    // 5. 测试链接
    private fun testApiConnection() {
        val apiKey = SettingsRepository.getApiKey(this, currentPreset)
        if (apiKey.isBlank()) {
            Toast.makeText(this, "请先填写 API 密钥", Toast.LENGTH_SHORT).show()
            return
        }

        val endpoint = try {
            SettingsRepository.getEndpoint(this, currentPreset)
        } catch (error: IllegalArgumentException) {
            Toast.makeText(this, error.message, Toast.LENGTH_LONG).show()
            return
        }

        pbTest.visibility = View.VISIBLE
        tvTestStatus.text = "正在检测..."
        tvTestStatus.setTextColor(Color.parseColor("#8E8E93"))

        scope.launch {
            val result = withContext(Dispatchers.IO) {
                ModelCatalog.testChatCompletions(endpoint)
            }
            pbTest.visibility = View.GONE

            if (result.isSuccess) {
                tvTestStatus.text = "连通成功 (${result.durationMs}ms)"
                tvTestStatus.setTextColor(Color.parseColor("#34C759"))
                Toast.makeText(this@AiSettingsActivity, "API 连通测试成功！响应延迟: ${result.durationMs}ms", Toast.LENGTH_SHORT).show()
            } else {
                val err = result.error ?: "未知错误"
                tvTestStatus.text = "连通失败"
                tvTestStatus.setTextColor(Color.parseColor("#FF3B30"))
                val dialog = createThemedDialogBuilder()
                    .setTitle("测试失败")
                    .setMessage("错误信息：$err\n\n请检查 API 密钥、接口地址及网络连通性。")
                    .setPositiveButton("确定", null)
                    .create()
                showAndStylizeDialog(dialog)
            }
        }
    }

    // 6. 角色选择与管理 (支持内置角色、自定义角色、新增、编辑、删除)
    private fun showRoleSelectorDialog() {
        val isNight = isNightMode()
        val colorTextPrimary = if (isNight) Color.parseColor("#EBEBF5") else Color.parseColor("#1F1F1F")
        val colorTextSecondary = if (isNight) Color.parseColor("#8E8E93") else Color.parseColor("#8E8E93")
        val colorAccent = if (isNight) Color.parseColor("#38ACFF") else Color.parseColor("#0099FF")

        val currentRole = SettingsRepository.getSelectedRole(this)
        val allRoles = SettingsRepository.getAllRoles(this)

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }

        var dialogRef: AlertDialog? = null

        // 顶部添加角色按钮
        val btnAddRole = TextView(this).apply {
            text = "+ 添加新角色"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(colorAccent)
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(12))
            setOnClickListener {
                dialogRef?.dismiss()
                showRoleEditorDialog(null)
            }
        }
        container.addView(btnAddRole)

        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(300))
        }

        val listLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        allRoles.forEach { role ->
            val isSelected = role.id == currentRole.id
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(8)
                }
                background = GradientDrawable().apply {
                    setColor(if (isSelected) (if (isNight) Color.parseColor("#263238") else Color.parseColor("#EDF6FF"))
                             else (if (isNight) Color.parseColor("#1C1C1E") else Color.parseColor("#F5F6F8")))
                    cornerRadius = dp(10).toFloat()
                    if (isSelected) {
                        setStroke(dp(1), colorAccent)
                    }
                }
                setPadding(dp(12), dp(10), dp(12), dp(10))
            }

            // 文本信息区（点击切换选中）
            val textLayout = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    SettingsRepository.setSelectedRoleId(this@AiSettingsActivity, role.id)
                    tvRoleValue.text = role.name
                    dialogRef?.dismiss()
                    Toast.makeText(this@AiSettingsActivity, "已切换为角色: ${role.name}", Toast.LENGTH_SHORT).show()
                }
            }

            val tvName = TextView(this).apply {
                text = role.name
                textSize = 15f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(if (isSelected) colorAccent else colorTextPrimary)
            }

            val tvPromptPreview = TextView(this).apply {
                text = role.prompt
                textSize = 12f
                setTextColor(colorTextSecondary)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(3), 0, 0)
            }

            textLayout.addView(tvName)
            textLayout.addView(tvPromptPreview)
            row.addView(textLayout)

            // 操作区：自定义角色显示「编辑」与「删除」
            if (!role.isBuiltIn) {
                val btnEdit = TextView(this).apply {
                    text = "编辑"
                    textSize = 13f
                    setTextColor(colorAccent)
                    setPadding(dp(8), dp(6), dp(8), dp(6))
                    setOnClickListener {
                        dialogRef?.dismiss()
                        showRoleEditorDialog(role)
                    }
                }

                val btnDelete = TextView(this).apply {
                    text = "删除"
                    textSize = 13f
                    setTextColor(Color.parseColor("#FF3B30"))
                    setPadding(dp(8), dp(6), dp(8), dp(6))
                    setOnClickListener {
                        dialogRef?.dismiss()
                        showDeleteConfirmDialog(role)
                    }
                }

                row.addView(btnEdit)
                row.addView(btnDelete)
            } else if (isSelected) {
                val tvCurrentTag = TextView(this).apply {
                    text = "当前"
                    textSize = 12f
                    setTextColor(colorAccent)
                    setPadding(dp(6), dp(2), dp(6), dp(2))
                }
                row.addView(tvCurrentTag)
            }

            listLayout.addView(row)
        }

        scroll.addView(listLayout)
        container.addView(scroll)

        val dialog = createThemedDialogBuilder()
            .setTitle("角色")
            .setView(container)
            .setNegativeButton("关闭", null)
            .create()

        dialogRef = dialog
        showAndStylizeDialog(dialog)
    }

    // 角色编辑 / 新建弹窗
    private fun showRoleEditorDialog(roleToEdit: Role?) {
        val isNight = isNightMode()
        val isCreating = roleToEdit == null

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(10))
        }

        val tvNameHint = TextView(this).apply {
            text = "角色名称"
            textSize = 13f
            setTextColor(if (isNight) Color.parseColor("#8E8E93") else Color.parseColor("#8E8E93"))
        }
        val etName = EditText(this).apply {
            hint = "例如：毒舌损友、英汉翻译家"
            setText(roleToEdit?.name ?: "")
            inputType = InputType.TYPE_CLASS_TEXT
            setTextColor(if (isNight) Color.parseColor("#EBEBF5") else Color.parseColor("#1F1F1F"))
            setHintTextColor(if (isNight) Color.parseColor("#636366") else Color.parseColor("#BCBCC0"))
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }

        val tvPromptHint = TextView(this).apply {
            text = "人设提示词"
            textSize = 13f
            setTextColor(if (isNight) Color.parseColor("#8E8E93") else Color.parseColor("#8E8E93"))
            setPadding(0, dp(12), 0, 0)
        }
        val etPrompt = EditText(this).apply {
            hint = "详细描述该角色的性格、语气规范与回复习惯..."
            setText(roleToEdit?.prompt ?: "")
            minLines = 4
            gravity = Gravity.TOP or Gravity.START
            setTextColor(if (isNight) Color.parseColor("#EBEBF5") else Color.parseColor("#1F1F1F"))
            setHintTextColor(if (isNight) Color.parseColor("#636366") else Color.parseColor("#BCBCC0"))
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }

        container.addView(tvNameHint)
        container.addView(etName)
        container.addView(tvPromptHint)
        container.addView(etPrompt)

        val dialog = createThemedDialogBuilder()
            .setTitle(if (isCreating) "添加新角色" else "编辑角色")
            .setView(container)
            .setPositiveButton("保存") { _, _ ->
                val name = etName.text.toString().trim()
                val prompt = etPrompt.text.toString().trim()
                if (name.isBlank()) {
                    Toast.makeText(this, "角色名称不能为空", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                if (prompt.isBlank()) {
                    Toast.makeText(this, "人设提示词不能为空", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }

                val roleId = roleToEdit?.id ?: System.currentTimeMillis().toString()
                val newRole = Role(
                    id = roleId,
                    name = name,
                    prompt = prompt,
                    isBuiltIn = false
                )
                SettingsRepository.saveCustomRole(this, newRole)
                SettingsRepository.setSelectedRoleId(this, newRole.id)
                tvRoleValue.text = newRole.name
                Toast.makeText(this, "已保存角色: $name", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .create()

        showAndStylizeDialog(dialog)
    }

    private fun showDeleteConfirmDialog(role: Role) {
        val dialog = createThemedDialogBuilder()
            .setTitle("删除角色")
            .setMessage("确定要删除角色「${role.name}」吗？此操作无法撤销。")
            .setPositiveButton("删除") { _, _ ->
                SettingsRepository.deleteCustomRole(this, role.id)
                val current = SettingsRepository.getSelectedRole(this)
                tvRoleValue.text = current.name
                Toast.makeText(this, "已删除角色「${role.name}」", Toast.LENGTH_SHORT).show()
                showRoleSelectorDialog()
            }
            .setNegativeButton("取消") { _, _ ->
                showRoleSelectorDialog()
            }
            .create()

        showAndStylizeDialog(dialog)
    }

    // 7. 推理强度选择抽屉
    private fun showReasoningPicker() {
        val items = arrayOf<CharSequence>("关闭", "低", "中", "高")
        val efforts = intArrayOf(
            SettingsRepository.REASONING_OFF,
            SettingsRepository.REASONING_LOW,
            SettingsRepository.REASONING_MEDIUM,
            SettingsRepository.REASONING_HIGH
        )
        val currentEffort = SettingsRepository.getReasoningEffort(this)
        val checkedIndex = efforts.indexOf(currentEffort).coerceAtLeast(0)

        val dialog = createThemedDialogBuilder()
            .setTitle("推理")
            .setSingleChoiceItems(items, checkedIndex, DialogInterface.OnClickListener { d, which ->
                val newEffort = efforts[which]
                SettingsRepository.setReasoningEffort(this, newEffort)
                tvReasoningValue.text = items[which]
                d.dismiss()
            })
            .setNegativeButton("取消", null)
            .create()

        showAndStylizeDialog(dialog)
    }

    private fun showContextCountInputDialog() {
        val currentCount = SettingsRepository.getContextCount(this)
        val etInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(currentCount.toString())
            setSelection(text.length)
            val isNight = isNightMode()
            setTextColor(if (isNight) Color.parseColor("#EBEBF5") else Color.parseColor("#1A1A1A"))
            setHintTextColor(if (isNight) Color.parseColor("#636366") else Color.parseColor("#C7C7CC"))
            hint = "0~1000 (0为关闭)"
        }

        val container = FrameLayout(this).apply {
            val padH = dp(20)
            val padV = dp(12)
            setPadding(padH, padV, padH, padV)
            addView(etInput)
        }

        val dialog = createThemedDialogBuilder()
            .setTitle("设置上下文条数")
            .setMessage("请输入 0 到 1000 之间的整数（输入 0 表示完全关闭上下文附带）：")
            .setView(container)
            .setPositiveButton("确定") { _, _ ->
                val text = etInput.text.toString().trim()
                val count = text.toIntOrNull()
                if (count == null || count !in 0..1000) {
                    Toast.makeText(this, "请输入 0~1000 范围内的有效整数", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                SettingsRepository.setContextCount(this, count)
                sbContextCount.progress = count
                tvContextCountValue.text = if (count == 0) "已关闭" else "$count 条"
                Toast.makeText(this, "上下文条数已更新为 $count 条", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .create()

        showAndStylizeDialog(dialog)
    }

    private fun showCompressThresholdPicker() {
        val options = arrayOf<CharSequence>(
            "1000 字符",
            "2000 字符",
            "4000 字符",
            "8000 字符",
            "15000 字符",
            "自定义"
        )
        val values = intArrayOf(1000, 2000, 4000, 8000, 15000, -1)
        val currentThreshold = SettingsRepository.getContextCompressThreshold(this)
        val selectedIdx = values.indexOf(currentThreshold).let { if (it >= 0) it else 5 }

        val dialog = createThemedDialogBuilder()
            .setTitle("选择压缩触发阈值")
            .setSingleChoiceItems(options, selectedIdx) { d, which ->
                d.dismiss()
                val targetValue = values[which]
                if (targetValue == -1) {
                    showCustomCompressThresholdDialog()
                } else {
                    SettingsRepository.setContextCompressThreshold(this, targetValue)
                    tvCompressThresholdValue.text = "$targetValue 字符"
                }
            }
            .setNegativeButton("取消", null)
            .create()

        showAndStylizeDialog(dialog)
    }

    private fun showCustomCompressThresholdDialog() {
        val currentVal = SettingsRepository.getContextCompressThreshold(this)
        val etInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(currentVal.toString())
            setSelection(text.length)
            val isNight = isNightMode()
            setTextColor(if (isNight) Color.parseColor("#EBEBF5") else Color.parseColor("#1A1A1A"))
            setHintTextColor(if (isNight) Color.parseColor("#636366") else Color.parseColor("#C7C7CC"))
            hint = "500~30000"
        }

        val container = FrameLayout(this).apply {
            val padH = dp(20)
            val padV = dp(12)
            setPadding(padH, padV, padH, padV)
            addView(etInput)
        }

        val dialog = createThemedDialogBuilder()
            .setTitle("自定义压缩阈值")
            .setMessage("请输入未压缩历史触发自动提炼的字符数阈值（500 ~ 30000）：")
            .setView(container)
            .setPositiveButton("确定") { _, _ ->
                val v = etInput.text.toString().trim().toIntOrNull()
                if (v == null || v !in 500..30000) {
                    Toast.makeText(this, "请输入 500~30000 之间的有效数字", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                SettingsRepository.setContextCompressThreshold(this, v)
                tvCompressThresholdValue.text = "$v 字符"
            }
            .setNegativeButton("取消", null)
            .create()

        showAndStylizeDialog(dialog)
    }

    private fun showCompressKeepTurnsPicker() {
        val options = arrayOf<CharSequence>("2 轮", "3 轮", "5 轮", "8 轮", "10 轮", "15 轮")
        val values = intArrayOf(2, 3, 5, 8, 10, 15)
        val currentTurns = SettingsRepository.getContextCompressKeepTurns(this)
        val selectedIdx = values.indexOf(currentTurns).let { if (it >= 0) it else 2 }

        val dialog = createThemedDialogBuilder()
            .setTitle("选择压缩保留最新轮数")
            .setSingleChoiceItems(options, selectedIdx) { d, which ->
                val turns = values[which]
                SettingsRepository.setContextCompressKeepTurns(this, turns)
                tvCompressKeepTurnsValue.text = "$turns 轮"
                d.dismiss()
            }
            .setNegativeButton("取消", null)
            .create()

        showAndStylizeDialog(dialog)
    }

    private fun showSessionManagerDialog() {
        scope.launch {
            val sessions = withContext(Dispatchers.IO) {
                SessionMemoryManager.getAllSessions(this@AiSettingsActivity)
            }

            if (sessions.isEmpty()) {
                val emptyDialog = createThemedDialogBuilder()
                    .setTitle("会话记忆管理")
                    .setMessage("暂无会话资料。QAI 在 QQ 消息服务就绪后持续保存可获取的消息；用户确认发送的回复另行记录。")
                    .setPositiveButton("知道了", null)
                    .create()
                showAndStylizeDialog(emptyDialog)
                return@launch
            }

            val items = sessions.map { sessionItem ->
                val typeTag = if (sessionItem.sessionType == SessionMemoryManager.SCENE_GROUP) "[群聊]" else "[私聊]"
                val summaryInfo = if (sessionItem.summary.isBlank()) "无长期提要" else "提要: ${sessionItem.summary.length}字"
                "$typeTag ${sessionItem.sessionTitle}\n$summaryInfo | 已观察: ${sessionItem.observedMessages}条 | 已确认回复: ${sessionItem.turnCount}轮"
            }.toTypedArray<CharSequence>()

            val dialog = createThemedDialogBuilder()
                .setTitle("会话记忆列表 (共 ${sessions.size} 个)")
                .setItems(items) { _, which ->
                    val chosen = sessions[which]
                    scope.launch {
                        val detail = withContext(Dispatchers.IO) {
                            SessionMemoryManager.getSession(this@AiSettingsActivity, chosen.sessionId)
                        }
                        if (detail != null) {
                            showSessionDetailDialog(detail)
                        }
                    }
                }
                .setNeutralButton("清空全部") { _, _ ->
                    showClearAllSessionsConfirmDialog()
                }
                .setNegativeButton("关闭", null)
                .create()

            showAndStylizeDialog(dialog)
        }
    }

    private fun showSessionDetailDialog(session: SessionMemory) {
        val typeStr = if (session.sessionType == SessionMemoryManager.SCENE_GROUP) "群聊" else "私聊"
        val summaryContent = if (session.summary.isBlank()) "(暂无浓缩长期记忆提要)" else session.summary
        val historyOverview = if (session.turns.isEmpty()) {
            "(暂无未归档历史对白)"
        } else {
            session.turns.takeLast(3).joinToString("\n") { turn ->
                "• 问: ${turn.userPrompt.take(30)}...\n  答: ${turn.assistantReply.take(30)}..."
            }
        }

        val message = "【会话标识】${session.sessionId}\n" +
                "【会话名称】${session.sessionTitle} ($typeStr)\n\n" +
                "【会话资料覆盖】已观察 ${session.observedMessages} 条消息，并非完整聊天档案\n\n" +
                "【长期事实记忆提要】\n$summaryContent\n\n" +
                "【最近对白记录 (共${session.turns.size}轮)】\n$historyOverview"

        val dialog = createThemedDialogBuilder()
            .setTitle("会话记忆详情")
            .setMessage(message)
            .setPositiveButton("删除该会话记忆") { _, _ ->
                scope.launch {
                    withContext(Dispatchers.IO) {
                        SessionMemoryManager.deleteSession(this@AiSettingsActivity, session.sessionId)
                    }
                    Toast.makeText(this@AiSettingsActivity, "已清除该会话的记忆数据", Toast.LENGTH_SHORT).show()
                    showSessionManagerDialog()
                }
            }
            .setNegativeButton("关闭") { _, _ ->
                showSessionManagerDialog()
            }
            .create()

        showAndStylizeDialog(dialog)
    }

    private fun showClearAllSessionsConfirmDialog() {
        val dialog = createThemedDialogBuilder()
            .setTitle("清空全部记忆")
            .setMessage("确定清空所有会话的已观察消息、图片资料、图片描述、会话理解及已确认回复记忆吗？\n此操作不可恢复。之后 QQ 新收到的消息会继续建立资料。")
            .setPositiveButton("确认清空") { _, _ ->
                scope.launch {
                    withContext(Dispatchers.IO) {
                        SessionMemoryManager.clearAllSessions(this@AiSettingsActivity)
                    }
                    Toast.makeText(this@AiSettingsActivity, "已成功清空全部会话记忆", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("取消") { _, _ ->
                showSessionManagerDialog()
            }
            .create()

        showAndStylizeDialog(dialog)
    }
}
