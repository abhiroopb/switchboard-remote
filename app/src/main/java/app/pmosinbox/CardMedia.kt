package app.pmosinbox

import android.graphics.BitmapFactory
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import org.json.JSONObject

/**
 * A card's pictures (1.9.3, rt-4b4b0b517dfa). Abhi on the Nudges design card, Mon Dec 21 2026 10:21 AM MYT: "I need to
 * see the options. Make sure that cards like this always have the options in the card or a link to them".
 *
 * The laptop sends `media` on a card: one row per picture or link, with the option letter it belongs to ("" for the
 * whole card), a short label, the /view page a tap opens and, for a picture, the /file bytes its thumbnail loads. The
 * open card draws each option's pictures as a row of thumbnails under that option, and the card's own next to the
 * options (above them on a plain card, right under them on a brief card, whose BriefCard draws the options); a tap opens the picture full size in the viewer, through host.openLink like every other link. Older apps
 * ignore `media` and show the same pictures as the links line under the card's summary.
 *
 * Only the paired laptop's own /view and /file pages and public https pages are kept (the laptop checks the same), so
 * no row can make the app fetch anything else. Thumbnails are decoded downsampled, at most [THUMB_BYTES] each.
 */
object CardMedia {
    data class Media(val option: String, val label: String, val url: String, val thumb: String)

    const val MAX = 16
    const val THUMB_BYTES = 6 * 1024 * 1024
    const val THUMB_DP = 112
    private val VIEW = Regex("^/view\\?ref=[A-Za-z0-9%._~-]{1,1500}$")
    private val THUMB = Regex("^/file\\?ref=[A-Za-z0-9%._~-]{1,1500}$")
    private val HTTPS = Regex("^https://[A-Za-z0-9.-]+\\.[A-Za-z]{2,}(?::443)?(?:/[^\\s]*)?$")

    /** One row as the card keeps it, or null when its links are not ones the app may open or fetch. */
    fun keep(option: String, label: String, url: String, thumb: String): Media? {
        val letter = option.trim().lowercase()
        if (letter.length > 1 || (letter.isNotEmpty() && letter[0] !in 'a'..'j')) return null
        val viewUrl = VIEW.matches(url)
        if (!viewUrl && !HTTPS.matches(url)) return null
        // A thumbnail only for the laptop's own picture, and only the same file the tap opens.
        val pic = if (viewUrl && THUMB.matches(thumb) && thumb.substringAfter("?ref=") == url.substringAfter("?ref=")) thumb else ""
        val words = label.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ").take(48).ifBlank { "Open" }
        return Media(letter, words, url, pic)
    }

    fun forOption(all: List<Media>, letter: String): List<Media> = all.filter { it.option == letter.lowercase() }

    fun cardLevel(all: List<Media>): List<Media> = all.filter { it.option.isEmpty() }

    /** The largest power of two that keeps the decoded picture at least [target] pixels on its short side, then more
     *  until its long side is at most [LONG_SIDE_FACTOR] thumbnails, so a long, thin picture never decodes huge. */
    fun sampleSize(width: Int, height: Int, target: Int): Int {
        var size = 1
        val short = minOf(width, height)
        val long = maxOf(width, height)
        if (short <= 0 || target <= 0) return 1
        while (short / (size * 2) >= target) size *= 2
        while (long / size > target * LONG_SIDE_FACTOR) size *= 2
        return size
    }

    private const val LONG_SIDE_FACTOR = 8
    private const val CACHE_BYTES = 8 * 1024 * 1024
    // Decoded thumbnails by /file path, so a card that draws twice (lite, then whole) or reopens fetches once.
    // Lazy, so the JVM unit tests that use only the pure helpers never touch an Android class.
    private val cache by lazy {
        object : android.util.LruCache<String, android.graphics.Bitmap>(CACHE_BYTES) {
            override fun sizeOf(key: String, value: android.graphics.Bitmap): Int = value.byteCount
        }
    }
    // One shared loader, two at a time, instead of a thread per picture on every draw.
    private val loader: java.util.concurrent.ExecutorService by lazy { java.util.concurrent.Executors.newFixedThreadPool(2) }

    /** The card's rows from its JSON (`media`), each through [keep]. */
    fun parse(item: JSONObject?): List<Media> {
        val arr = item?.optJSONArray("media") ?: return emptyList()
        val out = ArrayList<Media>()
        for (i in 0 until minOf(arr.length(), MAX)) {
            val o = arr.optJSONObject(i) ?: continue
            keep(o.optString("option"), o.optString("label"), o.optString("url"), o.optString("thumb"))?.let { out.add(it) }
        }
        return out
    }

    /**
     * A row of thumbnails (a picture) and link chips (a page), sideways-scrolling when they do not fit. Each loads its
     * picture off the main thread through the paired laptop's API; one that fails keeps its label. A tap opens it.
     */
    fun strip(host: MainActivity, pal: Palette, items: List<Media>, scale: Float): View {
        val row = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, Ui.dp(host, 8), 0, 0)
        }
        val size = Ui.dp(host, THUMB_DP)
        for (m in items) {
            val cell = Ui.vbox(host, 0, 0).apply {
                isClickable = true
                isFocusable = true
                contentDescription = "Open picture: ${m.label}"
                setOnClickListener { host.openLink(m.url) }
                val ta = host.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
                foreground = ta.getDrawable(0)
                ta.recycle()
            }
            if (m.thumb.isNotEmpty()) {
                val img = ImageView(host).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    background = pal.rounded(pal.cardHigh, Ui.dpf(host, 10f), Ui.dp(host, 1), pal.line)
                    clipToOutline = true
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                cell.addView(img, LinearLayout.LayoutParams(size, size))
                load(host, m.thumb, size, img)
            }
            cell.addView(Ui.text(host, m.label, 12f * scale, if (m.thumb.isEmpty()) pal.accent else pal.muted).apply {
                maxLines = 2
                setPadding(0, Ui.dp(host, 4), 0, 0)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(size, ViewGroup.LayoutParams.WRAP_CONTENT))
            row.addView(cell, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { marginEnd = Ui.dp(host, 8) })
        }
        return HorizontalScrollView(host).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
    }

    /** One picture, cropped to its frame, that opens large on a tap. */
    fun picture(host: MainActivity, pal: Palette, m: Media, radiusDp: Float, sizeDp: Int = THUMB_DP): View = ImageView(host).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        background = pal.rounded(pal.cardHigh, Ui.dpf(host, radiusDp))
        clipToOutline = true
        isClickable = true
        isFocusable = true
        contentDescription = "Open picture: ${m.label}"
        setOnClickListener { host.openLink(m.url) }
        load(host, m.thumb, Ui.dp(host, sizeDp), this)
    }

    /** Pictures side by side in equal parts of the width, no captions (2.0.0). */
    fun shelf(host: MainActivity, pal: Palette, items: List<Media>, heightDp: Int, radiusDp: Float): View = LinearLayout(host).apply {
        items.forEachIndexed { i, m -> addView(picture(host, pal, m, radiusDp),
            LinearLayout.LayoutParams(0, Ui.dp(host, heightDp), 1f).apply { if (i > 0) marginStart = Ui.dp(host, 8) }) }
    }

    /** A picture's own bytes: the phone's copy while it is new, else the laptop's, else the phone's however old. */
    private fun bytes(host: MainActivity, path: String): ByteArray {
        val store = CardStore.at(host.filesDir)
        val now = System.currentTimeMillis()
        val had = store.get(CardStore.Kind.PICTURE, path, now)
        if (had != null && now - had.at < NEW_MS) return had.bytes
        val ticket = store.ticket()
        return try { host.api.getBytes(path, THUMB_BYTES).second.also { store.put(CardStore.Kind.PICTURE, path, "", it, now, ticket) } }
            catch (e: Exception) { had?.bytes ?: throw e }
    }
    private const val NEW_MS = 24 * 3600_000L

    /** Every picture of a new list that isn't on the phone yet (CardKeeper). Off the main thread. */
    fun keepAll(api: Api, store: CardStore, paths: List<String>, ticket: Int, read: MutableSet<String>) {
        for (p in paths) if (store.get(CardStore.Kind.PICTURE, p, System.currentTimeMillis()) != null) read.add(p) else try {
            store.put(CardStore.Kind.PICTURE, p, "", api.getBytes(p, THUMB_BYTES).second, System.currentTimeMillis(), ticket)
            read.add(p)
        } catch (e: Api.Failed) { read.add(p) } catch (e: java.io.IOException) { return }
    }

    private fun load(host: MainActivity, file: String, size: Int, into: ImageView) {
        val path = file
        val kept = "$size $file"
        synchronized(cache) { cache.get(kept) }?.let { into.setImageBitmap(it); return }
        loader.execute {
            val bmp = try {
                val bytes = bytes(host, path)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, size) }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            } catch (e: Exception) {
                null
            } catch (e: OutOfMemoryError) {   // a picture too big to decode shows no thumbnail, never a crash
                null
            }
            if (bmp != null) synchronized(cache) { cache.put(kept, bmp) }
            host.runOnUiThread { if (bmp != null && !host.isFinishing && !host.isDestroyed) into.setImageBitmap(bmp) }
        }
    }
}
