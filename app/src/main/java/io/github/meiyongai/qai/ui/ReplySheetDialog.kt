package io.github.meiyongai.qai.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.app.Dialog
import android.view.View
import android.view.animation.PathInterpolator
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.doOnPreDraw

/** Closing releases UI/generation before the exit animation; independent sends keep running. */
internal class ReplySheetDialog(
    private val activity: Activity,
    private val host: ReplySheetHost,
    private val sheet: View,
    private val onClosing: () -> Unit,
) : Dialog(activity, android.R.style.Theme_Material_Light_NoActionBar) {
    var isClosing: Boolean = false
        private set
    private var motion: ValueAnimator? = null
    private var fraction = 0f

    init {
        host.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> applyFraction(fraction) }
        host.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) {
                cancelMotion()
                if (!isClosing) { isClosing = true; onClosing() }
            }
        })
    }

    override fun show() {
        sheet.alpha = 0f
        sheet.doOnPreDraw { if (!isClosing) animateTo(1f, 260L) {} }
        super.show()
    }

    override fun dismiss() {
        if (isClosing) return
        val activityClosing = activity.isFinishing || activity.isDestroyed
        isClosing = true
        host.blockTouches = true
        onClosing()
        window?.let { WindowInsetsControllerCompat(it, host).hide(WindowInsetsCompat.Type.ime()) }
        if (activityClosing || !isShowing || !sheet.isLaidOut || !host.isAttachedToWindow) {
            cancelMotion()
            finishDismiss()
        } else {
            animateTo(0f, 200L, ::finishDismiss)
        }
    }

    private fun animateTo(target: Float, durationMs: Long, finished: () -> Unit) {
        cancelMotion()
        if (!ValueAnimator.areAnimatorsEnabled() || fraction == target) {
            applyFraction(target)
            finished()
            return
        }
        applyFraction(fraction)
        motion = ValueAnimator.ofFloat(fraction, target).apply {
            duration = durationMs
            interpolator = if (target == 1f) PathInterpolator(0.2f, 0f, 0f, 1f)
                else PathInterpolator(0.4f, 0f, 1f, 1f)
            addUpdateListener { applyFraction(it.animatedValue as Float) }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) { motion = null; finished() }
            })
        }
        motion?.start()
    }

    private fun applyFraction(value: Float) {
        fraction = value
        sheet.translationY = (sheet.height + host.paddingBottom) * (1f - value)
        sheet.alpha = value
        host.scrimOpacity = 0.32f * value
    }

    private fun cancelMotion() {
        motion?.apply { removeAllListeners(); removeAllUpdateListeners(); cancel() }
        motion = null
    }

    private fun finishDismiss() { super.dismiss() }
}
