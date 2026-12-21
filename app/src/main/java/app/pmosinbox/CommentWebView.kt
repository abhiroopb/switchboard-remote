package app.pmosinbox

import android.content.Context
import android.graphics.Rect
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.webkit.WebView

/**
 * The viewer's WebView with Comment in its text-selection bar (batch 2, rt-8d9e79bee53a). WebView starts that bar on
 * itself (View.startActionMode, floating type); wrapping its callback here adds the item each time the bar is built or
 * redrawn, which a menu edit after the bar opened would lose on the next selection change. Everything else goes to
 * WebView's own callback unchanged, so Copy, Select all and Share work as before.
 */
class CommentWebView(context: Context) : WebView(context) {

    /** Set while the page is a note: called with the bar still open, so the selection is still there to read. */
    var onComment: ((ActionMode) -> Unit)? = null

    /** Whether the page on screen may offer Comment: a Markdown note only (security review), checked per bar. */
    var canComment: () -> Boolean = { false }

    override fun startActionMode(callback: ActionMode.Callback?, type: Int): ActionMode? {
        val inner = callback
        if (inner == null || onComment == null || !canComment() || type != ActionMode.TYPE_FLOATING) {
            return super.startActionMode(callback, type)
        }
        return super.startActionMode(Wrapped(inner), type)
    }

    private inner class Wrapped(private val inner: ActionMode.Callback) : ActionMode.Callback2() {
        private fun addItem(menu: Menu) {
            // Order 0 with SHOW_AS_ACTION_ALWAYS keeps it first in the bar rather than under the overflow (seen on API 36).
            if (onComment != null && menu.findItem(ITEM) == null) {
                menu.add(Menu.NONE, ITEM, 0, "Comment").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            }
        }

        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            val ok = inner.onCreateActionMode(mode, menu)
            addItem(menu)
            return ok
        }

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
            val changed = inner.onPrepareActionMode(mode, menu)
            val had = menu.findItem(ITEM) != null
            addItem(menu)
            return changed || !had
        }

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            if (item.itemId == ITEM) {
                onComment?.invoke(mode)
                return true
            }
            return inner.onActionItemClicked(mode, item)
        }

        override fun onDestroyActionMode(mode: ActionMode) = inner.onDestroyActionMode(mode)

        override fun onGetContentRect(mode: ActionMode, view: View, outRect: Rect) {
            (inner as? ActionMode.Callback2)?.onGetContentRect(mode, view, outRect) ?: super.onGetContentRect(mode, view, outRect)
        }
    }

    companion object {
        const val ITEM = 0x5b2c
    }
}
