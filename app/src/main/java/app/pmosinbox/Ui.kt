package app.pmosinbox

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable

/** Colors for day and night, matching the laptop's inbox and viewer pages. */
class Palette(context: Context) {
    val night = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    val bg = if (night) Color.rgb(22, 21, 20) else Color.rgb(246, 245, 242)
    val card = if (night) Color.rgb(32, 31, 29) else Color.WHITE
    val ink = if (night) Color.rgb(238, 235, 230) else Color.rgb(28, 27, 25)
    val muted = if (night) Color.rgb(163, 159, 151) else Color.rgb(107, 104, 98)
    val line = if (night) Color.rgb(52, 50, 46) else Color.rgb(228, 225, 219)
    val accent = if (night) Color.rgb(127, 183, 222) else Color.rgb(31, 95, 139)
    val mine = if (night) Color.rgb(28, 52, 70) else Color.rgb(223, 236, 246)
    val report = if (night) Color.rgb(40, 38, 30) else Color.rgb(250, 246, 232)
    val code = if (night) Color.rgb(45, 43, 40) else Color.rgb(238, 236, 231)
    val running = Color.rgb(46, 160, 67)
    val waiting = Color.rgb(219, 109, 40)
    val idle = Color.rgb(140, 140, 140)

    fun rounded(color: Int, radiusPx: Float, stroke: Int = 0, strokeColor: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = radiusPx
            if (stroke > 0) setStroke(stroke, strokeColor)
        }

    fun stateColor(state: String): Int = when (state) {
        "working" -> running
        "blocked" -> waiting
        else -> idle
    }
}

/** Window insets on Android 10 too (WindowInsets.Type is API 30; minSdk is 29). */
object Ui {
    fun barInsets(insets: android.view.WindowInsets, withIme: Boolean): android.graphics.Insets =
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            val types = android.view.WindowInsets.Type.systemBars() or
                (if (withIme) android.view.WindowInsets.Type.ime() else 0)
            insets.getInsets(types)
        } else {
            @Suppress("DEPRECATION")
            insets.systemWindowInsets
        }

    fun consumed(insets: android.view.WindowInsets): android.view.WindowInsets =
        if (android.os.Build.VERSION.SDK_INT >= 30) android.view.WindowInsets.CONSUMED
        else @Suppress("DEPRECATION") insets.consumeSystemWindowInsets()
}
