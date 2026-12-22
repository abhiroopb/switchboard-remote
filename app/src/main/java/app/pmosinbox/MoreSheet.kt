package app.pmosinbox

import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog

/**
 * More, the last place in the bottom bar (Switchboard 2.0.0, rt-7a982e06ed4a): Workers, wmux and Nudges with everything
 * they do today, then Files and Settings. Each opens the screen it always had. The terminal keeps its own screen and its
 * own text box, so words meant for CoS can't land in it.
 */
class MoreSheet(private val host: MainActivity) {

    class Row(val icon: Int, val label: String, val under: String, val go: () -> Unit)

    fun show(rows: List<Row>) {
        if (!host.canShowDialog()) return
        val pal = Palette(host)
        val scale = host.prefs.textPercent / 100f
        val sheet = BottomSheetDialog(host)
        val skin = TodayLook.skin(TodayLook.dark(host))
        val list = Ui.vbox(host, 0, 8)
        list.addView(View(host).apply { background = TodayLook.round(host, skin.quiet and 0x00FFFFFF or (0x99 shl 24), 2f) },
            LinearLayout.LayoutParams(Ui.dp(host, 32), Ui.dp(host, 4)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = Ui.dp(host, 2); bottomMargin = Ui.dp(host, 4) })
        list.addView(Ui.text(host, "More", 22f * scale, pal.ink, bold = true).apply {
            isAccessibilityHeading = true
            setPadding(Ui.dp(host, 20), Ui.dp(host, 12), Ui.dp(host, 20), Ui.dp(host, 8))
        })
        for (r in rows) list.addView(Ui.hbox(host).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = Ui.dp(host, 64)
            setPadding(Ui.dp(host, 20), Ui.dp(host, 8), Ui.dp(host, 20), Ui.dp(host, 8))
            isClickable = true
            isFocusable = true
            TodayLook.ripple(this)
            contentDescription = "${r.label}. ${r.under}"
            androidx.core.view.ViewCompat.setAccessibilityDelegate(this, TodayLook.ButtonRole)
            setOnClickListener { sheet.dismiss(); r.go() }
            addView(ImageView(host).apply {
                setImageResource(r.icon)
                imageTintList = Ui.tint(pal.ink)
                scaleType = ImageView.ScaleType.CENTER
                background = TodayLook.round(host, skin.high, skin.small)
            }, LinearLayout.LayoutParams(Ui.dp(host, 44), Ui.dp(host, 44)))
            addView(Ui.vbox(host).apply {
                setPadding(Ui.dp(host, 14), 0, 0, 0)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                addView(Ui.text(host, r.label, 17f * scale, pal.ink, bold = true))
                addView(Ui.text(host, r.under, 14f * scale, pal.muted))
            }, TodayLook.fill())
        }, TodayLook.wide())
        sheet.setContentView(ScrollView(host).apply { addView(list); setPadding(0, 0, 0, Ui.dp(host, 24)); clipToPadding = false })
        sheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        sheet.behavior.skipCollapsed = true
        host.track(sheet)
        sheet.show()
    }
}
