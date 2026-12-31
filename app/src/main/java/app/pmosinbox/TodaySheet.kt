package app.pmosinbox

import android.animation.ValueAnimator
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.view.ViewCompat
import org.json.JSONObject

/**
 * One item of the Today page, opened (Switchboard 2.0.0, rt-624f8eaf02a3): what it is, what he can do, and what each tap
 * will do. The main action comes first, the source email is a tap away, and typed or spoken words always work. The same
 * sheet carries One by one, with "2 of 5" and what comes next.
 *
 * Swiping an open card left or right goes to the next or the one before in its list, and does nothing else (build 40). Abhi, Wed Dec
 * 30 2026: "Allow me to swipe left and right between the cards". Drop and Later are buttons here.
 *
 * His step has its options and Done. Something that is only to read says so and has Got it. Done never shows there.
 */
class TodaySheet(private val host: MainActivity, private val tab: TodayTab) {

    private val pal = Palette(host)
    private val dark = TodayLook.dark(host)
    private val skin = TodayLook.skin(dark)
    private val ink = skin.ink
    private val quiet = skin.quiet
    private val scale get() = host.prefs.textPercent / 100f
    private val large get() = scale * host.resources.configuration.fontScale > 1.3f

    private val short get() = host.resources.configuration.screenHeightDp < 480
    private var drawnShort = false

    /** The dimmed page behind, and the sheet over it. */
    val view: FrameLayout = object : FrameLayout(host) {
        // The buttons are in the same place on every item, so the second half of a double tap would answer the next one.
        override fun dispatchTouchEvent(e: android.view.MotionEvent): Boolean {
            if (leaving || turning) return true
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { deaf = android.os.SystemClock.uptimeMillis() < settled; touching = true }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    touching = false
                    if (owed) postDelayed({ if (owed && !touching) remark() }, 50)     // after the tap, which Android posts too
                }
            }
            return deaf || super.dispatchTouchEvent(e)
        }
        override fun onInterceptTouchEvent(e: android.view.MotionEvent): Boolean = pull(e)
        @android.annotation.SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: android.view.MotionEvent): Boolean = pull(e) || super.onTouchEvent(e)
    }.apply { visibility = View.GONE }

    // --- pulling it down (Abhi, Thu Dec 24 2026: "Swiping down on the cards isn't very smooth") --------------------------------
    // It follows his finger from anywhere on it while its words are at their top, and then closes or goes back in one movement.
    // Before, only the small bar at its top could be pulled, and it jumped when he let go.
    private val slop = android.view.ViewConfiguration.get(host).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var pullable = false
    /** How far down before it is a pull. A thumb that rolls on a button at the bottom is still a tap. */
    private var least = slop
    /** Where his finger would be with the card at rest. */
    private var from = 0f
    private var pulling = false
    /** On its way back up after he let go. */
    private var returning = false
    private var leaving = false
    /** Something changed while it moved, so it is drawn once it is still: a drawing takes away what is under his finger. */
    private var heldBuild = false
    private var speed: android.view.VelocityTracker? = null

    /** Every touch on the page comes through here first. True: the pull is the card's, and nothing on it gets the touch. */
    private fun pull(e: android.view.MotionEvent): Boolean {
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                downX = e.rawX; downY = e.rawY
                speed?.recycle()
                speed = android.view.VelocityTracker.obtain().apply { addMovement(e) }
                val at = IntArray(2).also { panel.getLocationOnScreen(it) }
                pullable = e.rawY >= at[1] && e.rawX >= at[0] && e.rawX < at[0] + panel.width
                least = if (scroll?.let { s -> s.getLocationOnScreen(at); e.rawY >= at[1] + s.height } == true) slop * 2 else slop
                if (returning && pullable) { panel.animate().cancel(); returning = false; pulling = true; from = e.rawY - panel.translationY }
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                speed?.addMovement(e)
                if (!pulling && !siding && pullable && e.pointerCount == 1 && CardRules.takesSide(e.rawX - downX, e.rawY - downY, least.toFloat()) &&
                    !panel.takesSide(downX, downY, e.rawX - downX)) {
                    siding = true
                    from = e.rawX - panel.translationX
                    panel.animate().cancel()
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (siding) { side(e.rawX - from); return true }
                if (!pulling && pullable && MoveLogic.pulls(e.rawX - downX, e.rawY - downY, least, panel.takesPull(downX, downY), e.pointerCount)) {
                    pulling = true
                    from = e.rawY - panel.translationY
                    panel.animate().cancel()
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (pulling) place(maxOf(0f, e.rawY - from))
            }
            // The finger that pulled is up and another is down: the card stays where it is and goes on with that one.
            android.view.MotionEvent.ACTION_POINTER_UP -> if (e.actionIndex == 0) {
                if (siding) from = e.getRawX(1) - panel.translationX
                else if (pulling) from = e.getRawY(1) - panel.translationY else pullable = false
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                speed?.apply { addMovement(e); computeCurrentVelocity(1000) }
                val v = speed?.yVelocity ?: 0f
                val across = speed?.xVelocity ?: 0f
                speed?.recycle()
                speed = null
                if (siding) { landSide(if (e.actionMasked == android.view.MotionEvent.ACTION_UP) across else 0f, e.actionMasked == android.view.MotionEvent.ACTION_UP); return true }
                if (pulling) { letGo(if (e.actionMasked == android.view.MotionEvent.ACTION_UP) v else 0f, e.actionMasked == android.view.MotionEvent.ACTION_UP); return true }
            }
        }
        return pulling || siding
    }

    // --- sideways, to the next card or the one before ------------------------------------------------------------------------
    private var siding = false
    /** On its way out or back after he let go. */
    private var turning = false

    /** The card beside the open one in its own list: 1 is the next, -1 the one before. Null at either end. */
    private fun neighbour(step: Int): TodayItem? {
        val cur = item ?: return null
        walk?.let { w -> return w.beside(step)?.let { tab.find(it) } }
        val all = tab.beside(cur)
        val n = all.indexOfFirst { it.key == cur.key }
        return if (n < 0) null else all.getOrNull(n + step)
    }

    /** It follows his finger, and holds back where there is no card to go to. */
    private fun side(x: Float) { panel.translationX = if (neighbour(if (x < 0) 1 else -1) == null) x / 5 else x }

    private fun landSide(v: Float, lifted: Boolean) {
        siding = false
        val step = if (lifted) CardRules.lands(panel.translationX, panel.width.toFloat(), v, Ui.dpf(host, 500f)) else 0
        slide(if (step == 0) null else neighbour(step), step)
    }

    private fun slide(to: TodayItem?, step: Int) {
        turning = true
        val end = Runnable { turning = false; if (to == null) settled(false) else turn(to, step) }
        if (!ValueAnimator.areAnimatorsEnabled()) { end.run(); return }
        panel.animate().setUpdateListener(null).translationX(if (to == null) 0f else -step * panel.width.toFloat()).setDuration(SIDE_MS)
            .setInterpolator(android.view.animation.DecelerateInterpolator()).withEndAction(end).start()
    }

    /** Only goes there. The card he leaves stays as it is, with what he typed on it. */
    private fun turn(to: TodayItem, step: Int) {
        if (item == null) { still(); return }
        heldBuild = false
        walk?.go(step)
        (host.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(view.windowToken, 0)
        show(walk?.at?.let { tab.find(it) } ?: tab.find(to.key) ?: to)
        if (!ValueAnimator.areAnimatorsEnabled()) return
        panel.translationX = step * panel.width.toFloat()
        panel.animate().setUpdateListener(null).translationX(0f).setDuration(SIDE_MS).setInterpolator(android.view.animation.DecelerateInterpolator()).start()
    }

    private fun place(y: Float) {
        panel.translationY = y
        scrim.alpha = 1f - (y / maxOf(1, panel.height)).coerceIn(0f, 1f)
    }

    private fun letGo(v: Float, lifted: Boolean) {
        pulling = false
        val out = lifted && MoveLogic.closes(panel.translationY, panel.height, v / host.resources.displayMetrics.density)
        val to = if (out) panel.height.toFloat() else 0f
        leaving = out
        returning = !out
        if (!ValueAnimator.areAnimatorsEnabled()) { settled(out); return }
        panel.animate().translationY(to).setDuration(MoveLogic.rest(kotlin.math.abs(to - panel.translationY), if (out) v else 0f))
            .setInterpolator(android.view.animation.DecelerateInterpolator())
            .setUpdateListener { place(panel.translationY) }.withEndAction { settled(out) }.start()
    }

    private fun settled(out: Boolean) {
        if (out) { close(); return }
        still()
        if (heldBuild) { heldBuild = false; settle(); build() }
    }

    /** At rest in its place, whatever it was doing. */
    private fun still() {
        panel.animate().setUpdateListener(null).cancel()
        pulling = false; returning = false; leaving = false; siding = false; turning = false
        panel.translationX = 0f
        place(0f)
    }

    private var deaf = false
    /** While his finger is down, a new mark on a button waits: drawing it takes the button away, and his tap with it. */
    private var touching = false
    private var owed = false
    /** Draws the open item again when only the marks on its buttons changed. */
    fun remark() {
        val i = item ?: run { owed = false; return }
        val moved = marked != marks(full(i))
        owed = touching && moved
        if (moved && !touching) build()
    }
    private var settled = 0L
    private fun settle() { settled = android.os.SystemClock.uptimeMillis() + SETTLE_MS }
    private val panel = Ui.vbox(host)
    private val scrim = View(host)

    private var item: TodayItem? = null
    private var walk: TodayLogic.Walk? = null
    private var scroll: SteadyScroll? = null
    private val composers = HashMap<String, Composer>()
    /** A laptop button that asked for words first: the next thing he sends from this item's box is its answer. */
    private var asking: Pair<String, TodayLogic.Button>? = null
    private val notes = HashMap<String, String>()
    private val whole = HashMap<String, JSONObject>()
    private val wholeFace = HashMap<String, String>()
    private val fetching = HashSet<String>()
    private val wholeFailed = HashSet<String>()
    // A newer list may omit a previously seen draft. Its card still needs an on-open check.
    private val draftKeys = HashSet<String>()
    private val draftDetails = TodayLogic.DraftDetails<JSONObject>()
    private var draftWords: View? = null
    /** What the draft's words on the card were drawn from. */
    private var drawn: String? = null
    /** Those words while they are checked again: out of sight in their own place, with what they were drawn from. */
    private var hidden: Pair<View, String>? = null
    /** How far down he had read, until the card is whole again and back there. It is shorter while its text is on the way. */
    private var readTo: Int? = null
    /** The card whose drawing waits for his dictation to end. */
    private var waits: String? = null
    private val folds = HashSet<String>()
    /** Answers he took back since the last list, for One by one. */
    private val undone = HashSet<String>()
    private val secretBoxes = HashSet<String>()
    /** A card whose text came ahead of him (CardKeeper). */
    fun kept(key: String) { if (item?.key == key && !typing() && full(item ?: return).lite != shownLite) drawWhenQuiet() }
    private var shownLite = false
    private val acts = ActionSheet(host, host.api, object : ActionSheet.Where {
        override val page get() = "today"
        override val anchor: View get() = tab.anchor
        override val stale get() = tab.refreshing
        override fun changed() { redraw(); tab.redraw() }   // the page too: an item the laptop kept open comes back (code review)
        override fun ask() = tab.ask()
        override fun current(i: TodayItem) = tab.find(i.key) ?: i
        override fun left(i: TodayItem) { answered(i.key); tab.pageLeft(i.key); tab.redraw() }
        override fun closed(i: TodayItem) = putAway(i.key)
        override fun undone(i: TodayItem) { undone(i.key); tab.pageBack(i.key) }
        override fun back(i: TodayItem, line: String) { undone(i.key); tab.pageBack(i.key); note(i.key, line); tab.redraw() }
        override fun day(i: TodayItem, to: DateLogic.Move?) {
            if (to != null) notes.remove(i.key)      // "Not saved" was about the try before this one
            tab.day(i, to)
        }
    })
    private val mail = MailPane(host)

    /** The same picker from a row as from the open item. */
    fun later(i: TodayItem, v: View) = acts.later(i, v)
    /** A row swiped to the right: the day the laptop named, with Change and Undo. */
    fun saveFor(i: TodayItem, day: CardRules.LaterDay): Boolean = acts.saveFor(i, day)

    val open: Boolean get() = item != null
    val openKey: String? get() = item?.key
    val walking: Boolean get() = walk != null
    fun undone(key: String) { undone.add(key) }

    init {
        view.addView(scrim.apply {
            setBackgroundColor(TodayLook.SCRIM)
            setOnClickListener { close() }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        panel.isClickable = true   // a tap on the sheet never reaches the page behind it
        ViewCompat.setAccessibilityPaneTitle(panel, "Item")
        // As tall as what it holds, up to the top of the page, so a short item leaves no empty middle.
        view.viewTreeObserver.addOnGlobalLayoutListener { makeRoom() }
        view.addView(Ui.MaxWidth(host, Ui.dp(host, 640)).apply {
            addView(panel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            .apply { topMargin = Ui.dp(host, 28) })
    }

    // --- opening and closing ------------------------------------------------------------------------------------------------

    fun open(i: TodayItem) { walk = null; if (tab.besideHere.none { it.key == i.key }) tab.besideHere = emptyList(); show(i, rise = item == null) }

    fun walk(w: TodayLogic.Walk) {
        walk = w
        val first = w.at?.let { tab.find(it) } ?: return
        show(first, rise = item == null)
    }

    private fun show(i: TodayItem, rise: Boolean = false) {
        if (item?.key != i.key) { host.alerts.other(); settle(); park(); asking = (parked.remove(i.key) ?: savedAsk(i))?.let { i.key to it }; wholeFailed.remove(i.key) }
        if (item?.key != i.key) { still(); heldBuild = false; scroll?.rest() }
        resetDraftDetails()
        item = i
        view.visibility = View.VISIBLE
        host.sheetUp(true)
        (tab.pageBehind).importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        build()
        fetchWhole(i)
        if (rise && ValueAnimator.areAnimatorsEnabled()) {
            panel.translationY = Ui.dpf(host, 120f)
            panel.animate().setUpdateListener(null).translationY(0f).setDuration(180).start()
        }
    }

    fun close() {
        if (item == null) return
        still()
        heldBuild = false
        item?.let { notes.remove(it.key) }
        item = null
        resetDraftDetails()
        walk = null
        park()
        asking = null
        view.visibility = View.GONE
        host.sheetUp(false)
        panel.removeAllViews()
        panel.tag = null
        scroll = null
        tab.pageBehind.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        (host.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(view.windowToken, 0)
    }

    fun back(): Boolean { if (item == null) return false; close(); return true }

    private fun resetDraftDetails() {
        draftDetails.reset()
        draftWords = null
        hidden = null
    }

    /** What the card is drawn from, to tell whether a new copy says the same. */
    private fun textOf(card: JSONObject): String = WHOLE_FIELDS.joinToString("\n") { card.opt(it)?.toString().orEmpty() }

    /** The list changed and this card's row didn't. Its draft may still have changed, so its words are asked for again while they
     *  stay on screen. Nothing is drawn unless they come back different or late, so his place, his typing and
     *  his dictation stay as they are. */
    private fun recheck(now: TodayItem) {
        val was = hidden ?: draftWords?.let { v -> drawn?.let { v to it } }
        resetDraftDetails()
        hidden = was
        fetchWhole(now)
        remark()
        if (was != null) view.postDelayed({ if (hidden === was) drawWhenQuiet() }, CHECK_MS)
    }

    /** Draws, once he isn't dictating: a drawing takes the box off the screen for a moment, and that ends a dictation. */
    private fun drawWhenQuiet() {
        val key = item?.key ?: return
        if (composers[key]?.box?.let { host.dictation.isActive(it) } == true) {
            if (waits == key) return
            waits = key
            view.postDelayed({ if (waits == key) { waits = null; if (item?.key == key) drawWhenQuiet() } }, SETTLE_MS)
            return
        }
        settle()    // shorter or longer, the text can move a button under his finger
        build()
    }

    fun pauseDraftDetails() {
        draftDetails.pause()
        hidden = null
        if (item?.let(::hasDraft) == true) {
            scroll?.rest()      // taken off the screen while it moved, it would hold up the drawing when he is back
            panel.removeAllViews()
        }
        draftWords = null
    }

    /** The tab is back on screen, or has left it. */
    fun screen(on: Boolean) {
        if (!on) pauseDraftDetails()
        host.sheetUp(on && item != null)
        if (on && draftDetails.resume()) {
            val i = item?.takeIf(::hasDraft) ?: return
            build()
            fetchWhole(i)
        }
    }

    /** Answered from here (or put off): the next one, or back to the page. `stays`: this tap doesn't finish the card, so it stays open
     *  and says what happens next (Abhi, Wed Dec 30 2026: "it showed a toast an then didn't seem to do anything for a while"). */
    fun answered(key: String, stays: Boolean = false) {
        if (stays && walk == null) { if (item?.key == key) remark(); return }
        val w = walk
        if (w != null) {
            undone.remove(key)
            w.finish(key)
            // One settled while he typed is no longer there to go to (code review).
            w.sync(tab.steps().map { it.key }.filter { it != key })
            if (item?.key == key) advance()
        }
        else if (item?.key == key) close()
    }

    /** A tap that asked for something on an email: One by one goes on, and it comes round again. Else back to the page. */
    private fun putAway(key: String) {
        if (item?.key != key) return
        val w = walk
        if (w?.following != null) { w.skip(); advance() } else close()
    }

    private fun advance() {
        val next = walk?.at?.let { tab.find(it) }
        if (next == null) close() else show(next)
    }

    fun note(key: String, text: String) { notes[key] = text }

    /** A refused answer may have changed what the card says, so its whole copy is fetched again. */
    fun forget(key: String) {
        whole.remove(key)
        wholeFailed.remove(key)
        val i = item?.takeIf { it.key == key && hasDraft(it) } ?: return
        resetDraftDetails()
        build()
        fetchWhole(i)
    }

    fun redraw() { if (item != null) build() }

    /** The laptop answered: a full text that failed to load gets another try. */
    fun reached() {
        val i = item ?: return
        mail.reached()
        val retry = if (hasDraft(i)) draftDetails.retry() else wholeFailed.remove(i.key)
        if (retry) { fetchWhole(i); build() }
    }

    /** The page has a new list: keep the open item true to it, and never take away one he is typing on. */
    fun follow(changedList: Boolean = false, draftOnly: Boolean = false) {
        val cur = item ?: return
        if (draftOnly && !hasDraft(cur)) return
        // The server can change disclosure without changing the list row's visible fields.
        val refreshDraft = changedList && hasDraft(cur)
        if (tab.onHandled && cur.handled && hasDraft(cur)) {
            // The Handled page may already have a newer row than the shorter Today list.
            if (refreshDraft) followRow(cur, cur, refreshDraft = true) else remark()
            return
        }
        val now = tab.find(cur.key)?.takeIf { it.open || it.briefing || cur.row.tier == TodayLogic.Tier.HANDLED } ?: tab.successor(cur.key) ?: tab.find(cur.key)
        if (now != null && now.key != cur.key) { walk?.replace(cur.key, now.key); becomes(cur, now); return }
        val typing = composers[cur.key]?.box?.let { it.hasFocus() && it.text.isNotBlank() } == true
        val w = walk
        if (w != null && !typing) {
            val was = w.at
            w.sync(tab.steps().map { it.key }, undone)
            undone.removeAll(tab.steps().map { it.key }.toSet())   // one still in Later comes back at the next list
            if (w.at != was) {
                if (now == null && was == cur.key) host.snack(tab.anchor, "That one was settled elsewhere.")
                advance()
                return
            }
        }
        if (now == null) {
            val settled = cur.row.step && notes[cur.key] == null && cur.key !in tab.answers.pending
            if (settled) notes[cur.key] = if (cur.typed) InboxTab.SETTLED else "This one is closed now. Nothing more is needed from you."
            if (refreshDraft && !settled) { recheck(cur); return }
            if (refreshDraft) { resetDraftDetails(); settle() }
            if (settled) build()
            if (refreshDraft) fetchWhole(cur)
            return
        }
        followRow(cur, now, refreshDraft)
    }

    /** A page reload can refresh an open draft from deeper in Handled than the Today list reaches. */
    fun followHandled(rows: List<TodayItem>, firstPage: Boolean) {
        val cur = item?.takeIf { it.handled } ?: return
        val now = rows.firstOrNull { it.key == cur.key && it.handled }
        if (!hasDraft(cur) && now?.let(::hasDraft) != true) return
        if (now != null) followRow(cur, now, refreshDraft = true)
        else if (firstPage) followRow(cur, cur, refreshDraft = true)
    }

    private fun followRow(cur: TodayItem, now: TodayItem, refreshDraft: Boolean) {
        val sameDraft = now.draftRefs == cur.draftRefs &&
            (!(hasDraft(cur) || hasDraft(now)) || now.draftPrivacy == cur.draftPrivacy)
        val same = now.version == cur.version && now.row.tier == cur.row.tier && now.typed == cur.typed &&
            CardAnswers.face(now.json) == CardAnswers.face(cur.json) && sameDraft
        val sameChoices = now.buttons == cur.buttons && now.bar == cur.bar && now.more == cur.more &&
            now.json.optString("why") == cur.json.optString("why")
        item = now
        if (same && sameChoices && refreshDraft && hasDraft(now)) recheck(now)
        else if (!same || refreshDraft) {
            resetDraftDetails()
            settle()   // a change in the text can move a button under his finger
            build()
            fetchWhole(now)
        } else remark()   // only the mark on a button changed, so his tap is still good
    }

    /** A newer message took the open item's place. The sheet moves to it with what he typed, and says so. */
    private fun becomes(cur: TodayItem, now: TodayItem) {
        val old = composers.remove(cur.key)
        val words = old?.box?.text?.toString().orEmpty()
        val focused = old?.box?.hasFocus() == true
        val ask = asking?.takeIf { it.first == cur.key }?.second?.let { a -> now.buttons.firstOrNull { it.id == a.id } }
        old?.box?.setText("")
        settle()
        resetDraftDetails()
        item = now
        asking = ask?.let { now.key to it }
        saveAsk(cur.key, null)
        if (ask != null) saveAsk(now.key, ask)
        notes[now.key] = "Something new came in on this. Read it before you answer."
        if (words.isNotBlank() && !cur.asksCode && !now.asksCode) composer(now).box.let { if (it.text.isBlank()) { it.setText(words); it.setSelection(it.text.length) } }
        build()
        fetchWhole(now)
        if (focused && takesWords(now)) keyboard(composer(now))
    }

    // --- the whole card --------------------------------------------------------------------------------------------------------

    private fun stands(i: TodayItem) = AnswerLogic.wholeStands(whole[i.key]?.optString("version"), i.version, wholeFace[i.key], CardAnswers.face(i.json))

    private fun hasDraft(i: TodayItem) = i.draftRefs.isNotEmpty() || i.key in draftKeys

    /** The item with its cut text made whole. What the Today list says about it (its section, why, buttons) stays. */
    private fun full(i: TodayItem): TodayItem {
        val draft = hasDraft(i)
        // The phone's own copy until the laptop's is here. A draft's stands only for the same edit of it (CardKeeper.face).
        val w = (if (draft) draftDetails.card else whole[i.key]?.takeIf { stands(i) }) ?: if (draft || i.lite) tab.keeper.card(i) else null
        if (!draft && w == null) return i
        val out = JSONObject(i.json.toString())
        if (draft) {
            // An older list or a saved Handled row can still contain the draft.
            out.optJSONObject("brief")?.remove("verbatim")
        }
        if (w == null) {
            out.put("lite", true)
        } else {
            for (f in WHOLE_FIELDS) if (w.has(f)) out.put(f, w.get(f))
            out.remove("lite")
        }
        return TodayItem(out)
    }

    private fun fetchWhole(i: TodayItem) {
        val draft = hasDraft(i)
        val request = if (draft) {
            draftKeys.add(i.key)
            draftDetails.begin(i.version, i.draftRefs) ?: return
        } else {
            if (!i.lite || i.key in fetching || i.key in wholeFailed || stands(i) || tab.keeper.card(i) != null) return
            fetching.add(i.key)
            wholeFace[i.key] = CardAnswers.face(i.json)
            null
        }
        val ticket = tab.keeper.ticket()
        Thread {
            fun card(path: String) = try { host.api.getJson(path, timeoutS = 20).optJSONObject("card")?.takeIf { it.optString("key") == i.key } } catch (e: Exception) { null }
            // Only Today checks whether a draft can be shown. Other Inbox cards still get their refusal reason first.
            val inboxCard = if (!draft && i.inbox) card(InboxCache.cardPath(i.key)) else null
            val got = (inboxCard ?: card(TodayApi.item(i.key))?.takeIf { !it.optBoolean("lite") })
                // Options from another version are never shown under this one, where a tap would pass as current.
                ?.takeIf { draft || i.options.isEmpty() || it.optString("version") == i.version }
            host.runOnUiThread {
                val refs = got?.let(TodayApi::draftRefs).orEmpty()
                if (got != null && refs == i.draftRefs && got.optString("version") == i.version && tab.besideHere.none { it.key == i.key }) tab.keeper.put(i, got, ticket)   // the briefing's words stay in memory
                val loaded = if (request != null) {
                    // Draft words must describe the same choices as the still-visible list buttons.
                    if (!draftDetails.finish(request, got, got?.optString("version"), refs)) return@runOnUiThread
                    draftDetails.card != null
                } else {
                    fetching.remove(i.key)
                    // A draft may have appeared since the ordinary list row was built.
                    if (refs.isNotEmpty()) draftKeys.add(i.key)
                    if (!hasDraft(i)) {
                        // One card may stand for several reports and carry a version of its own.
                        if (got != null) whole[i.key] = got.put("version", i.version) else wholeFailed.add(i.key)
                    }
                    got != null
                }
                val cur = item?.takeIf { it.key == i.key } ?: return@runOnUiThread
                if (cur.version != i.version) wholeFailed.remove(i.key)
                fetchWhole(cur)   // the card changed while its text was on the way: once more, for the new one
                val back = hidden
                if (request != null && back != null && draftDetails.card?.let(::textOf) == back.second) {
                    hidden = null
                    waits = null        // nothing is left to draw, so nothing may swallow his next tap
                    draftWords = back.first.apply { visibility = View.VISIBLE }
                    return@runOnUiThread
                }
                if (request != null) { drawWhenQuiet(); return@runOnUiThread }
                if (loaded) settle()    // the longer text can move a button under his finger
                build()
            }
        }.start()
    }

    /** While he types, Send is the one thing to press: the buttons step aside until the keyboard goes. */
    private var buttons: View? = null
    private var typing: () -> Boolean = { false }
    private fun makeRoom() {
        if (item != null && short != drawnShort) { drawnShort = short; panel.post { redraw() } }   // turned on its side, or back
        val want = if (typing()) View.GONE else View.VISIBLE
        buttons?.let { if (it.visibility != want) it.visibility = want }
    }

    // --- drawing ----------------------------------------------------------------------------------------------------------------

    private var marked = ""
    /** Everything drawn that isn't the card's own: the marks on its buttons, what is happening with it, and whether an answer is on its way. */
    private fun marks(i: TodayItem) = listOf(tab.refreshing && LiveRule.marks(i.json, (i.buttons + i.bar + i.more).map { it.label }),
        now(i), waits(i), tab.age().isNotEmpty()).joinToString("\n")

    /** What happens with it after his tap, on the card itself (TapNow, then the laptop's own line). */
    private fun now(i: TodayItem): CardRules.Now? = TapNow.of(i.json, android.os.SystemClock.elapsedRealtime())
        ?: if (waits(i)) CardRules.Now("Your answer is on its way.", "queued") else null
    /** An answer to it is on its way, so there is nothing to press until it lands. */
    private fun waits(i: TodayItem) = i.row.tier != TodayLogic.Tier.HANDLED && tab.answers.waiting(i.key)
    private fun build() {
        if (pulling || returning || leaving || siding || turning) { heldBuild = true; return }
        if (panel.tag == item?.key && scroll?.holdMoving() == true) return
        val i = full(item ?: return)
        marked = marks(i)
        shownLite = i.lite
        val tone = if (i.briefing) TodayLook.brief(dark) else TodayLook.tone(i.row.tier, dark)
        if (panel.tag != i.key) readTo = null else if (readTo == null) readTo = scroll?.scrollY
        val y = readTo ?: 0
        val entire = !i.lite
        hidden = null
        waits = null
        val before = composers[i.key]
        val focused = before?.box?.hasFocus() == true
        panel.removeAllViews()
        draftWords = null
        panel.tag = i.key
        panel.background = TodayLook.part(host, skin.sheet, 28f, 0f)
        panel.addView(top(i, tone))

        val box = Ui.vbox(host, SIDE, 0)
        val foot = Ui.vbox(host, SIDE, 0).apply { setPadding(paddingLeft, Ui.dp(host, 12), paddingRight, Ui.dp(host, 4)) }
        words(i, tone, box)
        cut(i, box)
        val waiting = waits(i)
        when {
            waiting -> {}
            byBar(i) -> barButtons(i, tone, foot)
            i.asksWho && i.options.isEmpty() -> {
                foot.addView(Ui.text(host, "Was this you?", 17f * scale, ink, bold = true).apply { setPadding(0, 0, 0, Ui.dp(host, 12)) })
                sideButtons(i, tone, foot)
                nextUp(foot)
            }
            i.row.step -> stepButtons(i, tone, box, foot)
            // Got it would close it over a worker's head, so work under way has only what the laptop offers and his words.
            i.row.tier == TodayLogic.Tier.HANDLED || i.row.tier == TodayLogic.Tier.WORKING -> {
                leadButton(i, tone)?.let { foot.addView(it, TodayLook.wide()) }
                sideButtons(i, tone, foot)
            }
            else -> readButtons(i, tone, box, foot)
        }
        // At large sizes, and with the phone on its side, the buttons scroll with the words, so none is ever cut off.
        // An email's stay at the bottom at any size, and scroll by themselves when they need more than their share (MailBar).
        val mailed = i.message.isNotEmpty()
        val flows = (large || short) && !mailed
        drawnShort = short
        // The email comes after every button in the scrolling part, so its arrival moves none of them down.
        if (!flows) email(i, box)
        folds(i, box)
        if (flows && foot.childCount > 0) box.addView(foot.apply { setPadding(0, Ui.dp(host, 8), 0, 0) }, TodayLook.wide())
        if (flows) email(i, box)
        box.addView(View(host), LinearLayout.LayoutParams(1, Ui.dp(host, 12)))
        scroll = SteadyScroll(host) { if (item != null) { settle(); build() } }.apply { addView(box); isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(Ui.dp(host, 20)) }
        panel.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val fixed: View = if (mailed) MailBar.capped(host, foot) else foot
        if (!flows && foot.childCount > 0) panel.addView(fixed, TodayLook.wide())
        val comp = composer(i)
        (comp.view.parent as? ViewGroup)?.removeView(comp.view)
        comp.view.setPadding(Ui.dp(host, SIDE - 16), Ui.dp(host, 4), Ui.dp(host, SIDE - 16), Ui.dp(host, 6))
        (comp.box.parent as? View)?.background = TodayLook.field(host)
        buttons = fixed.takeIf { !flows && foot.childCount > 0 }
        comp.onText = { makeRoom() }
        typing = { host.typing && comp.box.hasFocus() }       // from the first tap, or a long approval pushes the box under the keyboard
        if (!waiting && takesWords(i)) panel.addView(comp.view, TodayLook.wide())
        drawn = if (draftWords != null) draftDetails.card?.let(::textOf) else null
        scroll?.let { s ->
            s.moved = { readTo = null }       // where he goes from here is his own
            s.post { s.scrollTo(0, y); if (entire && s === scroll) readTo = null }
        }
        if (focused && comp === before) keyboard(comp)   // never the rest of a code into an ordinary box
    }

    private fun top(i: TodayItem, tone: TodayLook.Tone): View {
        val col = Ui.vbox(host)
        col.addView(FrameLayout(host).apply {
            contentDescription = "Close"
            isClickable = true
            isFocusable = true
            ViewCompat.setAccessibilityDelegate(this, TodayLook.ButtonRole)
            setOnClickListener { close() }
            addView(View(host).apply { background = pal.rounded(quiet and 0x80FFFFFF.toInt(), Ui.dpf(host, 3f)) },
                FrameLayout.LayoutParams(Ui.dp(host, 32), Ui.dp(host, 4), Gravity.CENTER))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(host, 32)))
        val w = walk
        val name = if (i.briefing) "Briefing" else i.row.tier.title
        val mark = if (!i.briefing) i.emoji else if (TodayLogic.evening(i.title)) "🌙" else "☀️"
        val about = about(i)
        col.addView(Ui.hbox(host).apply {
            setPadding(Ui.dp(host, SIDE), Ui.dp(host, 4), Ui.dp(host, 8), 0)
            minimumHeight = Ui.dp(host, 48)
            addView(TodayLook.icon(host, mark, tone, 44))
            addView(Ui.vbox(host).apply {
                setPadding(Ui.dp(host, 12), 0, Ui.dp(host, 8), 0)
                addView(Ui.text(host, name, 15f * scale, tone.word, bold = true).apply {
                    ViewCompat.setAccessibilityHeading(this, true)
                    // What a swipe does, for a screen reader.
                    if (neighbour(1) != null) ViewCompat.addAccessibilityAction(this, "Next card") { _, _ -> neighbour(1)?.let { turn(it, 1) }; true }
                    if (neighbour(-1) != null) ViewCompat.addAccessibilityAction(this, "Card before") { _, _ -> neighbour(-1)?.let { turn(it, -1) }; true }
                })
                if (about.isNotEmpty()) addView(Ui.text(host, about, 14.5f * scale, quiet, maxLines = 2))
            }, TodayLook.fill())
            val place = w?.place ?: place(i)
            if (place.isNotEmpty()) addView(Ui.text(host, place, 14.5f * scale, quiet).apply { setPadding(Ui.dp(host, 8), 0, Ui.dp(host, SIDE - 8), 0) })
        })
        return col
    }

    /** Beside its section's name: when it is due and who waits, or that nothing is needed, or what was done with it. */
    private fun about(i: TodayItem): String = when {
        i.row.tier == TodayLogic.Tier.HANDLED -> i.handledLine
        i.row.step -> listOf(tab.line(i).takeIf { i.row.dueAt > 0 }.orEmpty(), i.row.why.trim().trimEnd('.')).filter { it.isNotEmpty() }.distinct().joinToString(" · ")
        i.row.tier == TodayLogic.Tier.WORKING -> "It stays in Later until all of it is done"
        else -> "Nothing for you to do"
    }

    private fun place(i: TodayItem): String {
        val all = tab.beside(i)
        val n = all.indexOfFirst { it.key == i.key }
        return if (n < 0 || all.size < 2) "" else "${n + 1} of ${all.size}"
    }

    /** Why it is here, its name, what happened, the pictures, the message behind it and its links. */
    private fun words(i: TodayItem, tone: TodayLook.Tone, box: LinearLayout) {
        val long = i.title.length > 60
        val title = Ui.text(host, i.title, (if (long) 21f else 24f) * scale, ink, bold = true).apply {
            setLineSpacing(0f, 1.06f)
            ViewCompat.setAccessibilityHeading(this, true)
        }
        TodayLook.balance(title)
        box.addView(title, TodayLook.wide(Ui.dp(host, 16)))
        val now = now(i)
        now?.let { box.addView(nowLine(it, tone), TodayLook.wide(Ui.dp(host, 14))) }
        tab.age().let { if (it.isNotEmpty()) box.addView(fact(CardRules.age(tab.keeper.at(i), System.currentTimeMillis()).ifEmpty { it })) }
        if (i.atComputer.isNotEmpty()) box.addView(fact("💻 " + i.atComputer))
        notes[i.key]?.takeIf { now?.failed != true }?.let { box.addView(Ui.hbox(host).apply {
            background = TodayLook.round(host, tone.body, minOf(skin.radius, 16f))
            setPadding(Ui.dp(host, 14), Ui.dp(host, 11), Ui.dp(host, 14), Ui.dp(host, 11))
            addView(Ui.text(host, "🔔", 16f * scale, ink).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO })
            addView(Ui.text(host, it, 15f * scale, ink).apply {
                setPadding(Ui.dp(host, 10), 0, 0, 0)
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }, TodayLook.fill())
        }, TodayLook.wide(Ui.dp(host, 16))) }
        // Words that may quote a message show where each link goes.
        fun say(t: String) = if (i.message.isEmpty()) t else TodayLogic.plain(t)
        val brief = i.brief?.let { b -> if (i.message.isEmpty()) b else b.copy(summary = say(b.summary), happened = b.happened.map { say(it) },
            next = say(b.next), verbatim = say(b.verbatim), details = say(b.details)) }
        if (brief != null) {
            if (brief.hasTop) {
                val top = BriefCard.build<Unit>(host, pal, brief.copy(title = "", details = ""), scale, { host.openLink(it) },
                    showTitle = false, foldKey = i.key, openFolds = folds)
                if (hasDraft(i) && brief.verbatim.isNotBlank()) draftWords = top
                box.addView(top, TodayLook.wide(Ui.dp(host, 12)))
            }
        } else {
            val sit = i.json.optString("situation").ifBlank { i.json.optString("summary") }
            if (sit.isNotBlank() && sit.replace("**", "").trim() != i.title) box.addView(MdView.of(host, pal, say(sit), { l -> host.openLink(l) }) { md(it, 17f) }, TodayLook.wide(Ui.dp(host, 8)))
            i.json.optString("body").ifBlank { i.json.optString("context") }.takeIf { it.isNotBlank() }
                ?.let { box.addView(MdView.of(host, pal, say(it), { l -> host.openLink(l) }) { t -> md(t, 16f) }, TodayLook.wide(Ui.dp(host, 8))) }
            i.json.optString("note").takeIf { it.isNotBlank() }?.let { box.addView(md(say(it), 16f).apply { setTextColor(quiet) }, TodayLook.wide(Ui.dp(host, 8))) }
        }
        if (i.left.isNotEmpty() && i.left.any { it !in about(i) }) box.addView(fact("Still to do: " + i.left.joinToString("; ")))
        // A code card with no box says why there is none.
        if (i.asksCode && !i.typed && i.row.step) box.addView(fact(i.json.optJSONObject("composer")?.optString("hint").orEmpty()
            .ifBlank { "The laptop is not waiting for a code now." }))
        val did = i.json.optJSONObject("did")?.optString("what").orEmpty()
        if (did.isNotBlank() && did.trimEnd('.') != about(i)) box.addView(fact("Nudges: $did"))
        tab.answers.cardPictures(i.json, pal, scale)?.let { box.addView(it, TodayLook.wide(Ui.dp(host, 4))) }
        for (l in i.links) {
            val label = TodayLogic.linkLabel(l.optString("label"), l.optString("url"))
            val blocked = l.optString("blocked")
            if (blocked.isNotBlank()) box.addView(fact("$label: $blocked"))
            else box.addView(linkRow("📄", label, tone) { host.openLink(l.optString("url")) }, TodayLook.wide(Ui.dp(host, 8)))
        }
    }

    /** One line under the title: sent, waiting, being worked on, done or not done. */
    private fun nowLine(n: CardRules.Now, tone: TodayLook.Tone): View = Ui.hbox(host).apply {
        val look = if (n.failed) TodayLook.tone(TodayLogic.Tier.URGENT, dark) else if (n.state == "done") TodayLook.tone(TodayLogic.Tier.LATER, dark) else tone
        background = TodayLook.round(host, look.body, minOf(skin.radius, 16f))
        setPadding(Ui.dp(host, 14), Ui.dp(host, 11), Ui.dp(host, 14), Ui.dp(host, 11))
        val mark = if (n.failed) "⚠️" else if (n.state == "done") "✅" else if (n.going) "⏳" else ""
        if (mark.isNotEmpty()) addView(Ui.text(host, mark, 16f * scale, ink).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO })
        addView(Ui.text(host, n.line, 15.5f * scale, ink, bold = true).apply {
            setPadding(if (mark.isEmpty()) 0 else Ui.dp(host, 10), 0, 0, 0)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }, TodayLook.fill())
    }

    /** The one filled button when the laptop named one of its own buttons, or a link (TodayItem.main). */
    private fun leadButton(i: TodayItem, tone: TodayLook.Tone): View? {
        val m = i.main ?: return null
        val lead = TodayLook.main(tone, dark)
        if (m.by == "link") return TodayLook.button(host, m.label, lead, filled = true, sp = 17f * scale, minDp = 56) { host.openLink(m.id) }
        val b = led(i) ?: return null
        // Done with it goes the way Done always has: it may wait on the phone while the laptop is away.
        return if (b.id == TodayLogic.HANDLED) TodayLook.button(host, m.label, lead, filled = true, sp = 17f * scale, minDp = 56) { tab.done(i, m.label) }
            else acts.button(i, b, lead, 17f * scale, filled = true, minDp = 56, says = m.label) { askFirst(i, it) }
    }
    private fun led(i: TodayItem): TodayLogic.Button? = i.main?.takeIf { it.by == "button" }?.let { m -> (i.bar + i.buttons).firstOrNull { it.id == m.id } }

    /** Last, and folded: earlier reports and the details, under any options. */
    private fun folds(i: TodayItem, box: LinearLayout) {
        fun say(t: String) = if (i.message.isEmpty()) t else TodayLogic.plain(t)
        if (i.earlier.isNotEmpty()) box.addView(BriefCard.detailsFold(host, pal, "Earlier in this project",
            i.earlier.joinToString("\n") { "- $it" }, scale, { host.openLink(it) }, i.key + "#earlier", folds))
        val details = say(i.brief?.details.orEmpty().ifBlank { i.json.optString("details") })
            .let { if (i.links.isNotEmpty() && it.startsWith("**Open:** ")) it.substringAfter("\n\n", "").trim() else it }
        // Straight under another line, without the fold's own gap.
        val under = if (box.getChildAt(box.childCount - 1)?.tag == LINE) -Ui.dp(host, 16) else 0
        if (details.isNotBlank()) box.addView(BriefCard.detailsFold(host, pal, "Details", details, scale, { host.openLink(it) }, i.key, folds,
            hint = "checks, notes and the full text"), TodayLook.wide(under))
    }

    /** Above any choice: the text here is short, or still on its way. */
    private fun cut(i: TodayItem, box: LinearLayout) {
        val failed = if (hasDraft(i)) draftDetails.failed else i.key in wholeFailed
        if (!i.lite && !(hasDraft(i) && failed)) return
        // The kept words of a draft stand under this, and never pass as the latest.
        box.addView(Ui.text(host, if (i.lite) InboxCache.wholeLine(failed) else "The laptop couldn't confirm this draft, so this is the copy saved on the phone. Tap to try again.", 15f * scale, if (failed) skin.accent else quiet, bold = failed).apply {
            setPadding(0, Ui.dp(host, 8), 0, 0)
            if (failed) {
                minHeight = Ui.touch(host); gravity = Gravity.CENTER_VERTICAL
                ViewCompat.setAccessibilityDelegate(this, TodayLook.ButtonRole)
                setOnClickListener { reached() }
            }
        })
    }

    /** His options (each with its pictures and what it does), then the card's own actions. */
    private fun stepButtons(i: TodayItem, tone: TodayLook.Tone, box: LinearLayout, foot: LinearLayout) {
        val opts = i.options
        // The laptop names the one filled button. One from before that has the app's own pick.
        val named = i.main
        val fill = if (i.asksWho) -1 else if (i.knows) opts.indexOfFirst { named?.by == "option" && it.optString("letter") == named.id }
            else TodayLogic.filled(opts.map { it.optBoolean("lean") }, opts.map { it.optBoolean("default") })
        val lead0 = leadButton(i, tone)
        if (tab.refreshing && LiveRule.card(i.json)) foot.addView(Ui.text(host, LiveRule.LINE, 15f * scale, quiet), TodayLook.wide())
        val offered = i.actions.filter { TodayLogic.fits(it.optString("id"), true) && it.optString("label").isNotBlank() && !(picks(i) && it.optString("id") in TodayLogic.PUT_OFF) }
        val beside = sideBySide(i)
        // A choice with a picture each shows them as things to pick. Up to four plain ones are the sheet's own buttons, in
        // the same places as on every other item, with what each does said above. More than that are cards.
        // An approval's terms stay on screen with its button. Too long for that, each choice is a card with its terms inside.
        val terms = i.row.approval
        val plain = beside == null && opts.size in 1..4 && !(terms && opts.sumOf { does(it).length + reason(it).length } > 260) && opts.none { CardMedia.forOption(i.media, it.optString("letter")).isNotEmpty() }
        if (beside != null) picks(i, beside, fill, tone, box)
        else if (plain) opts.forEachIndexed { n, o -> outcome(o, tone)?.let {
            if (terms) foot.addView(it, TodayLook.wide(Ui.dp(host, if (foot.childCount == 0) 0 else 10)))
            else box.addView(it, TodayLook.wide(Ui.dp(host, if (n == 0) 16 else 10)))
        } }
        else opts.forEachIndexed { n, o -> box.addView(option(i, o, tone, n == fill), TodayLook.wide(Ui.dp(host, if (n == 0) 16 else 8))) }
        val lead = TodayLook.main(tone, dark)
        fun pick(o: JSONObject, first: Boolean) = TodayLook.button(host, (if (first && i.knows) named?.label ?: name(o) else name(o)) + mark(i, o), if (first) lead else TodayLook.side(dark), filled = first,
            sp = (if (first) 17f else 15f) * scale, minDp = if (first) 56 else 48) { tab.answer(i, o, CardAnswers.now(host)) }
            .apply { contentDescription = spoken(o) + mark(i, o) }
        if (plain && fill >= 0) foot.addView(pick(opts[fill], true), TodayLook.wide(if (foot.childCount == 0) 0 else Ui.dp(host, 14)))
        val choices = if (plain) opts.filterIndexed { n, _ -> n != fill }.map { pick(it, false) } else emptyList()
        lead0?.let { foot.addView(it, TodayLook.wide(if (foot.childCount == 0) 0 else Ui.dp(host, 14))) }
        val main = if (i.knows) offered.firstOrNull { named?.by == "action" && it.optString("id") == named.id } else if (opts.isEmpty()) offered.getOrNull(TodayLogic.mainAction(offered.map { it.optString("id") }, i.row.person.isNotEmpty())) else null
        if (main != null) foot.addView(TodayLook.button(host, said(main, named?.label), lead, filled = true, sp = 17f * scale, minDp = 56) {
            tab.action(i, main, CardAnswers.now(host)) }.apply { describe(main) }, TodayLook.wide())
        // The Inbox's routes don't know a message, an alert or a trip step, so its Done goes by the Today route. With a
        // person waiting, the laptop's offer to draft the reply leads (code review: such a step had no way to finish).
        val finish = !i.inbox && main == null && led(i)?.id != TodayLogic.HANDLED
        val again = i.buttons.firstOrNull { it.id == "again" }      // work that stopped: another try leads, and it isn't Done
        val reply = if (i.knows) null else if (finish && i.row.person.isNotEmpty() && again == null) i.buttons.firstOrNull { it.id == "reply" } else again.takeIf { finish }
        if (reply != null) foot.addView(acts.button(i, reply, lead, 17f * scale, filled = true, minDp = 56) { askFirst(i, it) }, TodayLook.wide())
        val first = !i.knows && reply == null && opts.isEmpty()
        val done = if (!finish) null else TodayLook.button(host, if (again != null) "Let it go" else "Done", if (first) lead else TodayLook.side(dark), filled = first,
            sp = (if (first) 17f else 15f) * scale, minDp = if (first) 56 else 48) { tab.done(i) }
        if (done != null && first) foot.addView(done, TodayLook.wide())
        val rest = offered.filter { it !== main }
        val own = choices + listOfNotNull(done.takeIf { !first }) + rest.map { a ->
            TodayLook.button(host, said(a), TodayLook.side(dark), filled = false, sp = 15f * scale, minDp = 48) { tab.action(i, a, CardAnswers.now(host)) }.apply { describe(a) }
        }
        // One grid: the card's own actions, then the laptop's while they fit. Something else is the box under them, in the
        // same place on every item. A question's box takes his words as the answer.
        val sent = if (i.typed || i.asksCode) emptyList()
            else i.buttons.dropLast(1).filter { it != reply && it.id != led(i)?.id && !(it.id == TodayLogic.LATER && picks(i)) }.take(TodayLogic.room(own.size))
        grid(i, foot, own + sent.map { sideButton(i, it) })
        nextUp(foot)
    }

    private fun name(o: JSONObject) = o.optString("label").ifBlank { o.optString("letter") }
    private fun said(a: JSONObject, name: String? = null) = (name ?: a.optString("label")).let { if (tab.refreshing && item?.let { i -> LiveRule.action(i.json, a) } == true) "$it · ${LiveRule.MARK}" else it }
    /** Said on a choice that waits for the live list, before he taps it. */
    private fun mark(i: TodayItem, o: JSONObject) = if (tab.refreshing && LiveRule.option(i.json, o)) " · ${LiveRule.MARK}" else ""
    private fun does(o: JSONObject) = TodayLogic.does(name(o), if (o.has("outcome")) o.optString("outcome") else null, o.optString("body"),
        o.optString("sentence"), item?.row?.approval == true)
    private fun spoken(o: JSONObject): String {
        val lean = o.optBoolean("lean")
        return listOf(name(o), if (lean) "Recommended" else "", does(o), if (lean) o.optString("reason") else "").map { it.trim().trimEnd('.') }.filter { it.isNotBlank() }.joinToString(". ")
    }
    private fun reason(o: JSONObject) = if (!o.optBoolean("lean")) "" else o.optString("reason").trim().trimEnd('.')

    /** Under the item: a choice by its button's name, and what a tap on it does. */
    private fun outcome(o: JSONObject, tone: TodayLook.Tone): View? {
        val what = does(o)
        if (what.isBlank() && !o.optBoolean("lean")) return null
        return Ui.vbox(host).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS   // its button says all of it
            addView(Ui.text(host, name(o), 16f * scale, ink, bold = true))
            if (what.isNotBlank()) addView(Ui.text(host, what, 15f * scale, quiet))
            if (o.optBoolean("lean")) addView(leanLine(o, tone))
        }
    }

    private fun leanLine(o: JSONObject, tone: TodayLook.Tone) = Ui.text(host, "Recommended" + reason(o).let { if (it.isEmpty()) "" else ": ${it.replaceFirstChar { c -> c.lowercase() }}" },
        15f * scale, skin.accent).apply { setPadding(0, Ui.dp(host, 1), 0, 0) }

    /** Pictures to pick from: a list, each picture beside its words and its own button. */
    private fun picks(i: TodayItem, pics: List<CardMedia.Media>, fill: Int, tone: TodayLook.Tone, box: LinearLayout) {
        val opts = i.options
        val lead = TodayLook.main(tone, dark)
        fun pick(n: Int) = TodayLook.button(host, "Pick" + mark(i, opts[n]), if (n == fill) lead else TodayLook.side(dark).copy(body = skin.higher),
            filled = n == fill, sp = 15f * scale, minDp = 48) { tab.answer(i, opts[n], CardAnswers.now(host)) }.apply { contentDescription = "Pick ${spoken(opts[n])}" + mark(i, opts[n]) }
        fun words(n: Int) = Ui.vbox(host).apply {
            addView(Ui.text(host, name(opts[n]), 16f * scale, ink, bold = true))
            does(opts[n]).takeIf { it.isNotBlank() }?.let { addView(Ui.text(host, it, 14.5f * scale, quiet)) }
            if (n == fill && opts[n].optBoolean("lean")) addView(leanLine(opts[n], tone))
        }
        opts.indices.forEach { n ->
            box.addView(Ui.hbox(host).apply {
                background = TodayLook.round(host, skin.high, 16f)
                setPadding(Ui.dp(host, 10), Ui.dp(host, 10), Ui.dp(host, 12), Ui.dp(host, 10))
                addView(CardMedia.picture(host, pal, pics[n], 10f), LinearLayout.LayoutParams(Ui.dp(host, 104), Ui.dp(host, 84)))
                addView(words(n).apply { setPadding(Ui.dp(host, 12), 0, Ui.dp(host, 10), 0) }, TodayLook.fill())
                if (!large) addView(pick(n), LinearLayout.LayoutParams(Ui.dp(host, 72), ViewGroup.LayoutParams.WRAP_CONTENT))
            }, TodayLook.wide(Ui.dp(host, if (n == 0) 20 else 8)))
            if (large) box.addView(pick(n), TodayLook.wide(Ui.dp(host, 8)))
        }
    }

    /** Every option's one picture, named by its letter, when each has exactly one: they read best next to each other. */
    private fun sideBySide(i: TodayItem): List<CardMedia.Media>? {
        if (i.options.size < 2) return null
        val each = i.options.map { o -> CardMedia.forOption(i.media, o.optString("letter")) to o }
        if (each.any { (m, _) -> m.size != 1 || m[0].thumb.isEmpty() }) return null
        return each.map { (m, o) -> m[0].copy(label = "${o.optString("letter").uppercase()}. ${o.optString("label")}") }
    }

    private fun View.describe(a: JSONObject) {
        val body = a.optString("body")
        contentDescription = if (body.isBlank()) a.optString("label") else "${a.optString("label")}. $body"
    }

    /** One option: its label, what it does, why when it is the recommended one, and its pictures. The whole
     *  row is the button. */
    private fun option(i: TodayItem, o: JSONObject, tone: TodayLook.Tone, filled: Boolean): View {
        val name = name(o)
        val lean = o.optBoolean("lean")
        val does = does(o)
        val lead = TodayLook.main(tone, dark)
        val fg = if (filled) lead.onHead else ink
        val row = Ui.vbox(host, 16, 12).apply {
            minimumHeight = Ui.dp(host, 56)
            gravity = Gravity.CENTER_VERTICAL
            background = TodayLook.pressable(fg, TodayLook.round(host, if (filled) lead.head else skin.high, minOf(skin.radius, 18f)))
            isClickable = true
            isFocusable = true
            ViewCompat.setAccessibilityDelegate(this, TodayLook.ButtonRole)
            contentDescription = listOf(name, if (lean) "Recommended" else "", does,
                if (lean) o.optString("reason") else "").filter { it.isNotBlank() }.joinToString(". ") + mark(i, o)
            setOnClickListener { tab.answer(i, o, CardAnswers.now(host)) }
            addView(Ui.text(host, (if (filled && i.knows) i.main?.label ?: name else name) + mark(i, o), 16f * scale, fg, bold = true))
            if (does.isNotBlank()) addView(Ui.text(host, does, 15f * scale, if (filled) lead.onHead else quiet).apply { setPadding(0, Ui.dp(host, 2), 0, 0) })
            if (lean) addView(leanLine(o, tone).apply { if (filled) setTextColor(lead.onHead) })
        }
        val pics = tab.answers.optionPictures(i.json, o.optString("letter"), pal, scale) ?: return row
        return Ui.vbox(host).apply { addView(pics, TodayLook.wide()); addView(row, TodayLook.wide(Ui.dp(host, 6))) }
    }

    /** Only to read: Got it, then what else fits. That nothing is needed stands beside its section's name. */
    private fun readButtons(i: TodayItem, tone: TodayLook.Tone, box: LinearLayout, foot: LinearLayout) {
        val main = leadButton(i, tone)
        val clear = !i.knows || i.main?.by == "clear"
        val got = TodayLook.button(host, "Got it", if (clear) TodayLook.main(tone, dark) else TodayLook.side(dark), filled = clear,
            sp = (if (clear) 17f else 15f) * scale, minDp = if (clear) 56 else 48) { if (i.briefing) close() else tab.gotIt(i) }
        if (main != null) foot.addView(main, TodayLook.wide()) else if (clear) foot.addView(got, TodayLook.wide())
        sideButtons(i, tone, foot, if (main != null || !clear) listOf(got) else emptyList())
    }

    /** The two or three things that fit this item, picked by the laptop. Something else is the box under them. */
    private fun sideButtons(i: TodayItem, tone: TodayLook.Tone, foot: LinearLayout, own: List<View> = emptyList()) {
        val sent = if (i.asksCode || (i.briefing && !i.hasButtons)) emptyList() else i.buttons.dropLast(1).filter { it.id != led(i)?.id && !(it.id == TodayLogic.LATER && picks(i)) }
        grid(i, foot, own + sent.map { sideButton(i, it) })
    }

    /** The laptop asks for a day, so one button here opens the days. On one that can't wait (an alert, a P0) the laptop says why. */
    private fun picks(i: TodayItem) = i.canLater || DayPicker.again.isNotEmpty() && i.actions.any { it.optString("id") in TodayLogic.PUT_OFF }

    private fun grid(i: TodayItem, foot: LinearLayout, views: List<View>) {
        val more = i.more.filter { !(it.id == TodayLogic.LATER && picks(i)) }
        val all = views + listOfNotNull(
            if (more.isEmpty()) null else MailBar.moreButton(host, dark, scale, more, { acts.wait(i, it) }) { b, v -> acts.press(i, b, v) { askFirst(i, b) } },
            if (picks(i)) TodayLook.button(host, if (i.briefing) "Save for later" else DateLogic.word(i.row.tier), TodayLook.side(dark), filled = false, sp = 15f * scale, minDp = 48) { acts.later(i, it) } else null,
            // Off his list, with Undo. Never an answer (contract, "Drop").
            if (i.canDrop && i.row.tier != TodayLogic.Tier.HANDLED) TodayLook.button(host, "Drop", TodayLook.side(dark), filled = false, sp = 15f * scale, minDp = 48) { tab.drop(i) }.apply {
                contentDescription = "Drop: take it off your list" } else null,
            if (i.message.isEmpty() || i.main?.by == "link" && i.main.id == i.link) null else MailBar.gmailButton(host, i.link, dark, scale) { host.snack(tab.anchor, it) })
        if (all.isNotEmpty()) foot.addView(acts.flow(all), TodayLook.wide(if (foot.childCount > 0) Ui.dp(host, 8) else 0))
    }

    /** An email whose choices the laptop sent whole (today_actions.bar). One with an Inbox card keeps that card's own. */
    private fun byBar(i: TodayItem) = i.bar.isNotEmpty() && !i.inbox && i.options.isEmpty() && !i.asksCode

    private fun barButtons(i: TodayItem, tone: TodayLook.Tone, foot: LinearLayout) {
        if (i.asksWho) foot.addView(Ui.text(host, "Was this you?", 17f * scale, ink, bold = true).apply { setPadding(0, 0, 0, Ui.dp(host, 12)) })
        val lead = if (i.knows) led(i) else TodayLogic.leads(i.bar, i.row.tier)
        if (i.knows && lead == null) leadButton(i, tone)?.let { foot.addView(it, TodayLook.wide()) }
        fun one(b: TodayLogic.Button): View {
            val main = b == lead
            val look = if (main) TodayLook.main(tone, dark) else TodayLook.side(dark)
            val sp = (if (main) 17f else 15f) * scale
            // Done with it goes the way Done always has: it may wait on the phone while the laptop is away.
            val says = if (main && i.knows) i.main?.label ?: b.label else b.label
            return if (b.id == TodayLogic.HANDLED) TodayLook.button(host, says, look, filled = main, sp = sp, minDp = if (main) 56 else 48) { tab.done(i, says) }
                else acts.button(i, b, look, sp, filled = main, minDp = if (main) 56 else 48, says = says) { askFirst(i, it) }
        }
        if (lead != null) foot.addView(one(lead), TodayLook.wide())
        grid(i, foot, i.bar.filter { it != lead && !(it.id == TodayLogic.LATER && picks(i)) }.map { one(it) })
        nextUp(foot)
    }

    /** Whether the box shows: a code card only while the laptop takes a code, and the briefing only when it has buttons. */
    private fun takesWords(i: TodayItem) = if (i.asksCode) i.typed else !i.briefing || i.hasButtons

    private fun sideButton(i: TodayItem, b: TodayLogic.Button): View =
        acts.button(i, b, TodayLook.side(dark), 15f * scale, minDp = 48) { askFirst(i, it) }

    private fun nextUp(foot: LinearLayout) {
        val next = walk?.following?.let { tab.find(it) } ?: return
        foot.addView(Ui.text(host, "Next: ${next.short}", 14.5f * scale, quiet, maxLines = 1).apply { setPadding(0, Ui.dp(host, 10), 0, 0) })
    }

    private fun fact(text: String) = Ui.text(host, text, 15f * scale, quiet).apply { setPadding(0, Ui.dp(host, 8), 0, 0) }

    private fun linkRow(emoji: String, label: String, tone: TodayLook.Tone, go: () -> Unit): View = Ui.hbox(host).apply {
        // A line like Details under it, so only buttons look like buttons.
        minimumHeight = Ui.dp(host, 52)
        tag = LINE
        background = android.graphics.drawable.LayerDrawable(arrayOf(android.graphics.drawable.ColorDrawable(skin.line),
            android.graphics.drawable.ColorDrawable(skin.sheet))).apply { setLayerInset(1, 0, Ui.dp(host, 1), 0, 0) }
        TodayLook.ripple(this)
        setPadding(0, Ui.dp(host, 8), 0, Ui.dp(host, 8))
        isClickable = true
        isFocusable = true
        contentDescription = label
        ViewCompat.setAccessibilityDelegate(this, TodayLook.ButtonRole)
        setOnClickListener { go() }
        addView(Ui.text(host, emoji, 18f * scale, ink).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO })
        addView(Ui.text(host, label, 15.5f * scale, ink, bold = true, maxLines = 3).apply { setPadding(Ui.dp(host, 12), 0, Ui.dp(host, 8), 0) }, TodayLook.fill())
        addView(TodayLook.chevron(host, quiet))
    }

    private fun md(text: String, sp: Float) = Ui.text(host, Render.markdown(text, { host.openLink(it) }, pal.accent, pal.code,
        host.resources.displayMetrics.density), sp * scale, ink).apply {
        setLineSpacing(0f, 1.2f)
        setTextIsSelectable(true)
        movementMethod = android.text.method.LinkMovementMethod.getInstance()
    }

    /** The whole message behind the item. It loads by itself (MailPane). */
    private fun email(i: TodayItem, box: LinearLayout) {
        if (i.message.isEmpty()) return
        box.addView(Ui.text(host, "The whole ${i.source.lowercase()}", 17f * scale, ink, bold = true).apply {
            setPadding(0, Ui.dp(host, 20), 0, 0); ViewCompat.setAccessibilityHeading(this, true) })
        box.addView(mail.view(i.message, i.title, pal, scale) { settle() }, TodayLook.wide())
    }

    // --- typed and spoken words ---------------------------------------------------------------------------------------------------

    /** An answer where the card takes one. Everywhere else his words are an ask about this item, for a worker. */
    private fun composer(i: TodayItem): Composer {
        CardAnswers.guardBox(host, i.json, composers, secretBoxes)
        val c = composers.getOrPut(i.key) {
            Composer(host, "", if (i.asksCode) null else (if (i.inbox) "inbox:" else "today:") + i.key, withImages = i.typed && !i.asksCode, secret = i.asksCode) { text, images -> typed(i.key, text, images) }
        }
        c.hint = asking?.takeIf { it.first == i.key }?.second?.asks
            ?: if (i.typed) i.json.optJSONObject("composer")?.optString("hint")?.takeIf { it.isNotBlank() } ?: "Say or type what to do"
            else "Something else? Say or type it"
        return c
    }

    /** Buttons whose words are typed but not sent, so what he wrote for "Ask for a change" never goes as anything else. */
    private val parked = HashMap<String, TodayLogic.Button>()
    private fun park() { asking?.let { (k, b) -> if (typing(k)) parked[k] = b else saveAsk(k, null) } }

    /** Words are in this item's box, not sent. */
    fun typing(key: String): Boolean = composers[key]?.box?.text?.isNotBlank() == true

    /** The button is saved beside the words, which the box saves itself, for when the app starts again. */
    private fun saveAsk(key: String, b: TodayLogic.Button?) = host.prefs.setDraft(ASKS + key, b?.id.orEmpty())
    private fun savedAsk(i: TodayItem): TodayLogic.Button? {
        val id = host.prefs.draft(ASKS + i.key)
        if (id.isEmpty()) return null
        val words = host.prefs.draft((if (i.inbox) "inbox:" else "today:") + i.key)
        return i.buttons.firstOrNull { it.id == id && it.asks.isNotEmpty() }.takeIf { words.isNotBlank() } ?: run { saveAsk(i.key, null); null }
    }

    private fun askFirst(i: TodayItem, b: TodayLogic.Button) {
        asking = i.key to b
        if (!i.asksCode) saveAsk(i.key, b)
        val c = composer(i)
        keyboard(c)   // the box itself asks the question
    }

    private fun keyboard(c: Composer) {
        c.box.post {
            c.box.requestFocus()
            (host.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.showSoftInput(c.box, 0)
        }
    }

    private fun typed(key: String, text: String, images: List<Attachments.Item>) {
        val i = item?.takeIf { it.key == key } ?: tab.find(key) ?: return
        val comp = composers[key]
        // A code typed as its window closed goes nowhere: not to CoS as words, and not back into the box.
        if (i.asksCode && !i.typed) {
            composers.remove(key)
            host.snack(tab.anchor, "The laptop stopped waiting for that, so nothing was sent.")
            build()
            return
        }
        val ask = asking?.takeIf { it.first == key && !i.asksCode }?.second
        val back = {
            comp?.restore(text, images)
            // The words come back with the button they were for (code review).
            if (ask != null) { saveAsk(key, ask); if (item?.key == key) { asking = key to ask; composer(i) } else parked[key] = ask }
        }
        if (ask != null || !i.typed) {
            asking = null
            saveAsk(key, null)
            acts.run(i, ask ?: i.buttons.last(), text, back = back)
            return
        }
        val n = images.size
        val line = "Sending your answer" + (if (n > 0) " and $n image${if (n > 1) "s" else ""}" else "") + " to ${i.json.optString("workstream_name")}"
        tab.answers.send(i.json, JSONObject().put("text", text), line, "/api/inbox/answer", images = images,
            restore = back, accepted = { composers.remove(key) })
    }

    companion object {
        /** Saved beside an item's typed words: the id of the button they are for. */
        const val ASKS = "asks:"
        /** The sheet's one side margin. */
        private const val SIDE = 20
        /** How long a new item takes no taps. */
        private const val SETTLE_MS = 500L
        private const val SIDE_MS = 150L
        /** How long a draft's words may be out of sight before the card says they are on their way. */
        private const val CHECK_MS = 1500L
        private const val LINE = "line"
        // Not the composer: the list always carries it whole, and an older copy could show a box that has closed.
        private val WHOLE_FIELDS = listOf("brief", "body", "details", "options", "situation", "note", "context")
    }
}
