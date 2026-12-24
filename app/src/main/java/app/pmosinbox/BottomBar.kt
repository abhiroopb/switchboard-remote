package app.pmosinbox

import android.content.Context
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.google.android.material.bottomnavigation.BottomNavigationView

/**
 * The bottom bar with room for six places (BarPlan). Material's own stops at five and throws on the next. Six are narrower,
 * so where the longest label doesn't fit its place, all of them take the same smaller size: no label is cut or wrapped, and
 * no place is dropped. Each is as wide as its share of the bar and as tall as the bar, so it stays over 48 dp to tap.
 */
class BottomBar(context: Context) : BottomNavigationView(context) {

    override fun getMaxItemCount(): Int = PLACES      // called while the parent is built, so it reads nothing of this class

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        fit(View.MeasureSpec.getSize(widthMeasureSpec))
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun fit(width: Int) {
        val places = menu.size()
        if (width <= 0 || places == 0) return
        val labels = ArrayList<TextView>()
        fun walk(v: View) { if (v is TextView) labels.add(v) else if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i)) }
        walk(this)
        val usual = Ui.dpf(context, USUAL_DP)
        val longest = labels.maxOfOrNull { l ->
            val paint = android.text.TextPaint(l.paint).apply { textSize = usual }
            paint.measureText(l.text.toString())
        } ?: return
        val size = BarPlan.labelSize(usual, longest, width.toFloat() / places - 2 * Ui.dpf(context, EDGE_DP), Ui.dpf(context, LEAST_DP))
        for (l in labels) if (kotlin.math.abs(l.textSize - size) > 0.5f) l.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
    }

    companion object {
        const val PLACES = 6
        /** Material draws these labels at 12 dp whatever the phone's text size, as the bar's height is fixed. */
        private const val USUAL_DP = 12f
        private const val LEAST_DP = 9f
        private const val EDGE_DP = 2f
    }
}
