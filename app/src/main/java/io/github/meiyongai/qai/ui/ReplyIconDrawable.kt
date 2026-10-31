package io.github.meiyongai.qai.ui

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import androidx.core.graphics.withScale
import androidx.core.graphics.withTranslation

internal enum class ReplyIcon { CHEVRON, RETRY }

/** Small native vector icons; no module resource IDs are resolved against QQ's resources. */
internal class ReplyIconDrawable(private val icon: ReplyIcon, color: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeWidth = 1.8f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val paths = when (icon) {
        ReplyIcon.CHEVRON -> listOf(Path().apply { moveTo(6f, 9f); lineTo(12f, 15f); lineTo(18f, 9f) })
        ReplyIcon.RETRY -> listOf(Path().apply { moveTo(20f, 3f); lineTo(20f, 9f); lineTo(14f, 9f) })
    }

    override fun draw(canvas: Canvas) {
        canvas.withTranslation(bounds.left.toFloat(), bounds.top.toFloat()) {
            withScale(bounds.width() / 24f, bounds.height() / 24f) {
                paths.forEach { drawPath(it, paint) }
                if (icon == ReplyIcon.RETRY) drawArc(4f, 4f, 20f, 20f, 40f, 285f, false, paint)
            }
        }
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }
    @Deprecated("Drawable opacity is not used for rendering")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
