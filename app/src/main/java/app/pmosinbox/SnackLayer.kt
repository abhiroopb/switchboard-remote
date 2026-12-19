package app.pmosinbox

import android.content.Context
import android.graphics.Rect
import android.view.MotionEvent
import androidx.coordinatorlayout.widget.CoordinatorLayout

/**
 * The layer snackbars show in (1.8.3), over the tabs, so a snackbar swipes away sideways (Abhi, Sat Dec 19 2026
 * ~3:05 PM MYT: "I need a way to swipe away alerts in switchboard as it blocks the input box").
 *
 * It takes a touch only when the touch starts on a snackbar. Every other touch goes on to the tab under it. Without
 * this, the swipe behavior of a snackbar that was touched once claims every later touch in the layer until the bar
 * goes, and the reply box under it stops answering (code review).
 */
class SnackLayer(context: Context) : CoordinatorLayout(context) {
    private val hit = Rect()

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && !onChild(ev.x, ev.y)) return false
        return super.dispatchTouchEvent(ev)
    }

    private fun onChild(x: Float, y: Float): Boolean = (0 until childCount).any { i ->
        val child = getChildAt(i)
        child.isShown && hit.also { child.getHitRect(it) }.contains(x.toInt(), y.toInt())
    }
}
