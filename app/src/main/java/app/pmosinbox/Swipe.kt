package app.pmosinbox

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.content.Context
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import kotlin.math.abs

/**
 * A card that swipes (Switchboard 1.4, rt-9b8284b7ed62; the owner, Dec 10 2026: "Swipe left should dismiss the
 * notification. Swipe right should put it in later for 3 hours"). Swiping left past a third of the width calls
 * `onLeft`; right calls `onRight`. Under the card, a coloured reveal with an icon and a word says what the swipe
 * does. A short or vertical drag springs back and scrolls as usual; a tap still reaches the card.
 */
class SwipeRow(
    context: Context,
    private val front: View,
    leftLabel: String,
    leftIcon: Int,
    leftColors: Pair<Int, Int>,
    rightLabel: String,
    rightIcon: Int,
    rightColors: Pair<Int, Int>,
    private val onLeft: () -> Unit,
    private val onRight: () -> Unit,
    /** Each item's `swipe` object decides: a defaulted card has no later, so it only swipes left (1.4). */
    private val allowLeft: Boolean = true,
    private val allowRight: Boolean = true,
) : FrameLayout(context) {

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val leftReveal = reveal(context, leftLabel, leftIcon, leftColors, Gravity.END or Gravity.CENTER_VERTICAL)
    private val rightReveal = reveal(context, rightLabel, rightIcon, rightColors, Gravity.START or Gravity.CENTER_VERTICAL)
    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private var done = false

    init {
        addView(leftReveal, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(rightReveal, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(front)
        leftReveal.visibility = View.INVISIBLE
        rightReveal.visibility = View.INVISIBLE
    }

    private fun reveal(c: Context, label: String, icon: Int, colors: Pair<Int, Int>, gravity: Int): View {
        val pal = Palette(c)
        return LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            this.gravity = gravity
            background = pal.rounded(colors.first, Ui.dpf(c, 16f))
            setPadding(Ui.dp(c, 24), 0, Ui.dp(c, 24), 0)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(ImageView(c).apply { setImageResource(icon); imageTintList = Ui.tint(colors.second) },
                LinearLayout.LayoutParams(Ui.dp(c, 22), Ui.dp(c, 22)))
            addView(Ui.text(c, label, 14f, colors.second, bold = true).apply { setPadding(Ui.dp(c, 8), 0, 0, 0) })
        }
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (done) return true
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = ev.x; downY = ev.y; dragging = false }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.x - downX
                val dy = ev.y - downY
                if (!dragging && abs(dx) > slop * 1.5f && abs(dx) > abs(dy) * 1.5f) {
                    dragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
            }
        }
        return dragging
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (done) return true
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = ev.x; downY = ev.y; return true }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.x - downX
                if (!dragging && abs(dx) > slop) { dragging = true; parent?.requestDisallowInterceptTouchEvent(true) }
                if (dragging) move(dx)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val dx = front.translationX
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                val past = abs(dx) > width / 3f && ev.actionMasked == MotionEvent.ACTION_UP
                if (past && ((dx < 0 && allowLeft) || (dx > 0 && allowRight))) fling(dx < 0) else settle()
                return true
            }
        }
        return super.onTouchEvent(ev)
    }

    private fun move(raw: Float) {
        val dx = if ((raw < 0 && !allowLeft) || (raw > 0 && !allowRight)) 0f else raw
        front.translationX = dx
        leftReveal.visibility = if (dx < 0) View.VISIBLE else View.INVISIBLE
        rightReveal.visibility = if (dx > 0) View.VISIBLE else View.INVISIBLE
    }

    private fun settle() {
        front.animate().translationX(0f).setDuration(180).setListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) { leftReveal.visibility = View.INVISIBLE; rightReveal.visibility = View.INVISIBLE }
        }).start()
    }

    /** Off the screen, then the action (the list redraws without this card). */
    fun fling(left: Boolean) {
        done = true
        move(if (left) -1f else 1f)
        performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
        front.animate().translationX(if (left) -width.toFloat() else width.toFloat()).setDuration(160)
            .setListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) { if (left) onLeft() else onRight() }
            }).start()
    }

    companion object {
        fun lp() = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }
}
