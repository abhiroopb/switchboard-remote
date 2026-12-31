package app.pmosinbox

import android.content.Context
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import android.widget.ScrollView

/**
 * A list that is never drawn again while it moves (rt-185ee517a889). Abhi, Thu Dec 24 2026: "Swiping down on the cards isn't very
 * smooth. Can you fix that". Every refresh takes all the rows out and puts new ones in, which stopped a scroll dead: Today waited
 * only for his finger to lift, and Later, Working on and Handled didn't wait at all. Now each asks `hold` first, and `draw` runs
 * once the list is still.
 */
class SteadyScroll(context: Context, private val draw: () -> Unit) : ScrollView(context) {
    private var touching = false
    /** Which touch this is, so the end of one never ends the next. */
    private var touch = 0
    private var movedAt = 0L
    private var owed = false
    /** He moved it himself: by finger, or by a screen reader's scroll. */
    var moved: (() -> Unit)? = null
    private val check = Runnable { if (owed) { if (touching || gliding) again() else { owed = false; draw() } } }

    /** It is scrolling, by his finger or by itself after he let go. */
    val gliding: Boolean get() = MoveLogic.gliding(SystemClock.uptimeMillis(), movedAt)

    /** True: his finger is on it or it is moving, so the drawing waits. */
    fun hold(): Boolean = wait(touching || gliding)

    /** The same, for a page where a finger that only rests must not keep the old words up. */
    fun holdMoving(): Boolean = wait(gliding)

    private fun wait(yes: Boolean): Boolean {
        owed = yes
        if (yes) again()
        return yes
    }

    private fun again() { removeCallbacks(check); postDelayed(check, MoveLogic.LOOK_MS) }

    /** Goes there by itself, and no drawing cuts it short. */
    fun glideTo(y: Int) { movedAt = SystemClock.uptimeMillis(); smoothScrollTo(0, y) }

    private fun lifted() { touching = false; if (owed) again() }

    /** The page left the screen, and its finger with it. */
    fun rest() { touching = false; movedAt = 0L }

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { touching = true; touch++ }
            // Android posts the click while the lift goes down to the button. A refresh already waiting in line would take the button
            // out before its click ran, and the tap was lost. So the touch ends in that line too: after what waits, before the click. Only a
            // refresh that joins the line during this one call can still come between. After the call, the click's own drawing would wait.
            MotionEvent.ACTION_UP -> { val mine = touch; post { if (mine == touch) lifted() } }
            MotionEvent.ACTION_CANCEL -> lifted()
        }
        return super.dispatchTouchEvent(e)
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        // Put back where it was after a drawing is no move of his.
        if (touching || gliding) { movedAt = SystemClock.uptimeMillis(); moved?.invoke() }
    }

    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean {
        val did = super.performAccessibilityAction(action, arguments)
        if (did && (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD || action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) moved?.invoke()
        return did
    }
}

/** When a list moves, and when a card he pulls down closes. Plain numbers, for unit tests. */
object MoveLogic {
    const val LOOK_MS = 50L
    private const val STILL_MS = 120L

    fun gliding(now: Long, movedAt: Long): Boolean = movedAt > 0 && now - movedAt < STILL_MS

    /** A pull is the card's own when it goes down more than sideways and nothing under the finger has more above it. */
    fun pulls(dx: Float, dy: Float, slop: Int, moreAbove: Boolean, fingers: Int): Boolean =
        fingers == 1 && !moreAbove && dy > slop && dy > kotlin.math.abs(dx) * 1.2f

    /** A sideways drag on a table that can't move that way (`more` false) is the card's, so the card turns (emulator run, Dec 31 2026). */
    fun passes(dx: Float, dy: Float, slop: Int, more: Boolean): Boolean = !more && kotlin.math.abs(dx) > slop && kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.5f

    /** Let go: it closes after a flick down, or past a quarter of its height, unless he was pushing it back up.
     *  `speed` is dp a second, down is more than 0. */
    fun closes(pulled: Float, height: Int, speed: Float): Boolean = pulled > 0 && when {
        speed > FLICK -> true
        speed < -FLICK / 2 -> false
        else -> pulled > height / 4f
    }

    /** How long the rest of the way takes: at the speed he let go with, within what still reads as one movement. */
    fun rest(left: Float, speed: Float): Long = if (speed <= 0f) SLOWEST else (left / speed * 1000).toLong().coerceIn(FASTEST, SLOWEST)

    private const val FLICK = 700f
    private const val FASTEST = 90L
    private const val SLOWEST = 220L
}

/** Whether a drag sideways at this place belongs to what is under it: a row of pictures or a wide table that can still move that way,
 *  a box he types in, or words he has selected. `dx` under 0 is a drag to the left. */
fun ViewGroup.takesSide(x: Float, y: Float, dx: Float): Boolean {
    val at = IntArray(2)
    for (n in childCount - 1 downTo 0) {
        val v: View = getChildAt(n)
        if (v.visibility != View.VISIBLE) continue
        v.getLocationOnScreen(at)
        if (x < at[0] || x >= at[0] + v.width || y < at[1] || y >= at[1] + v.height) continue
        if (v.canScrollHorizontally(if (dx < 0) 1 else -1) || v is EditText && v.hasFocus() || v is android.widget.TextView && v.hasSelection() ||
            v is ViewGroup && v.takesSide(x, y, dx)) return true
    }
    return false
}

/** Whether anything at this place on the screen can still scroll up, or is a box he types in. Then a pull down is for that. */
fun ViewGroup.takesPull(x: Float, y: Float): Boolean {
    val at = IntArray(2)
    for (n in childCount - 1 downTo 0) {
        val v: View = getChildAt(n)
        if (v.visibility != View.VISIBLE) continue
        v.getLocationOnScreen(at)
        if (x < at[0] || x >= at[0] + v.width || y < at[1] || y >= at[1] + v.height) continue
        if (v.canScrollVertically(-1) || v is EditText && v.hasFocus() || v is ViewGroup && v.takesPull(x, y)) return true
    }
    return false
}
