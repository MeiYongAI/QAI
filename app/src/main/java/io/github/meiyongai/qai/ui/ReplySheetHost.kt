package io.github.meiyongai.qai.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.widget.FrameLayout
import androidx.core.view.isNotEmpty

/** Re-measures the bottom sheet as its inset-adjusted window changes size. */
internal class ReplySheetHost(context: Context) : FrameLayout(context) {
    private val navigationPaint = Paint()
    private val scrimPaint = Paint().apply { color = Color.BLACK; alpha = 0 }
    var blockTouches: Boolean = false
    var scrimOpacity: Float = 0f
        set(value) { field = value.coerceIn(0f, 1f); scrimPaint.alpha = (255 * field).toInt(); invalidate() }
    var navigationColor: Int
        get() = navigationPaint.color
        set(value) { navigationPaint.color = value; invalidate() }
    var navigationInset: Int = 0
        set(value) { field = value; invalidate() }

    init { setWillNotDraw(false) }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean = blockTouches || super.onInterceptTouchEvent(event)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)
        // Draw behind gesture navigation too, where edge-to-edge makes the bar transparent.
        canvas.drawRect(0f, (height - navigationInset).toFloat(), width.toFloat(), height.toFloat(), navigationPaint)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val size = ReplySheetSize.fit(
            MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight,
            MeasureSpec.getSize(heightMeasureSpec) - paddingTop - paddingBottom,
            resources.displayMetrics.density,
        )
        if (isNotEmpty()) {
            // A cap is not a requested height: short content must not leave a large empty sheet.
            getChildAt(0).measure(
                MeasureSpec.makeMeasureSpec(size.width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(size.height, MeasureSpec.AT_MOST),
            )
        }
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
    }
}
