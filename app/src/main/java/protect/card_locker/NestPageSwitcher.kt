package protect.card_locker

import android.animation.ValueAnimator
import android.os.Build
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.FrameLayout

/** +1 enters from the right, -1 from the left, 0 switches without motion. */
internal fun nestSlideDirection(from: Int, to: Int, rtl: Boolean, reduceMotion: Boolean): Int =
    if (reduceMotion) 0 else to.compareTo(from) * if (rtl) -1 else 1

/** One host for legacy cards and Compose pages, with navigation fixed outside it. */
internal class NestPageSwitcher(private val frame: FrameLayout) {
    private var current: View? = null
    private var generation = 0
    private val ease = AccelerateDecelerateInterpolator()
    private var onSettled: (() -> Unit)? = null

    init {
        frame.addOnLayoutChangeListener { _, l, _, r, _, oldL, _, oldR, _ ->
            if (r - l != oldR - oldL) settle()
        }
    }

    private fun settle(notify: Boolean = true) {
        generation++
        for (i in 0 until frame.childCount) {
            val child = frame.getChildAt(i)
            child.animate().cancel()
            child.translationX = 0f
            child.visibility = if (child === current) View.VISIBLE else View.GONE
            child.importantForAccessibility = if (child === current) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        val callback = onSettled
        onSettled = null
        if (notify) callback?.invoke()
    }

    fun show(target: View, direction: Int, afterMotion: () -> Unit = {}) {
        val outgoing = current
        if (outgoing === target) {
            if (onSettled != null) onSettled = afterMotion else afterMotion()
            return
        }
        settle(notify = false)
        current = target
        onSettled = afterMotion
        if (outgoing == null || direction == 0 || frame.width == 0 ||
            (Build.VERSION.SDK_INT >= 26 && !ValueAnimator.areAnimatorsEnabled())) {
            settle()
            return
        }

        val token = generation
        val distance = frame.width.toFloat() * direction
        outgoing.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        target.translationX = distance
        target.visibility = View.VISIBLE
        target.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        target.bringToFront()
        outgoing.animate().translationX(-distance).setDuration(250).setInterpolator(ease).start()
        target.animate().translationX(0f).setDuration(250).setInterpolator(ease)
            .withEndAction { if (generation == token) settle() }.start()
    }
}

/** Home shows counts from both stores; data pages sync their own store. */
internal fun familySyncGroup(section: NestSection): Int = when (section) {
    NestSection.TASKS -> 1
    NestSection.CARDS, NestSection.SHOPPING, NestSection.PLANS -> 2
    NestSection.HOME -> 3
}
