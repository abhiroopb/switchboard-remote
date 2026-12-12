package app.pmosinbox

import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import com.google.android.material.button.MaterialButton
import java.io.ByteArrayOutputStream

/**
 * Images attached to one message (Switchboard 1.3, rt-b7265fdc4a3d; the owner, Dec 10 2026: "I need to be able to
 * attach images to Switchboard"). Used by CoS messages, typed Inbox answers and the New worker brief.
 *
 * Privacy: a photo is decoded and re-encoded on the phone as a plain JPEG, at most 2560 px on its long side. The
 * re-encode writes no EXIF at all, so the GPS location, the camera and the time never leave the phone; the laptop
 * strips metadata again on its side. Upload goes only to the paired laptop, over Tailscale, with the pairing cookie.
 */
class Attachments(private val host: MainActivity, private val onChange: () -> Unit) {

    class Item(val jpeg: ByteArray, val thumb: Bitmap) {
        /** The laptop's id once uploaded; a retry never uploads the same image twice. */
        @Volatile var id: String? = null
        /** Where the laptop keeps it (1.5.7: the wmux tab types it into the pane). */
        @Volatile var path: String? = null
    }

    val items = mutableListOf<Item>()
    /** The composer's draft key (rt-001308af7ada): a camera photo taken just before Android killed the app finds its
     *  composer again by this key once the tab is rebuilt. Null for the new-worker sheet. */
    var key: String? = null
    val isEmpty: Boolean get() = items.isEmpty()

    fun clear() {
        items.clear()
        onChange()
    }

    /** Moves the images out (for a message being sent) and leaves this composer empty. */
    fun take(): List<Item> = items.toList().also { clear() }

    /** Puts images back (a send that failed keeps what was attached). */
    fun restore(back: List<Item>) {
        items.addAll(0, back.filter { it !in items })
        while (items.size > MAX) items.removeAt(items.size - 1)
        onChange()
    }

    /** The attach button: Photos or Camera. */
    fun button(): MaterialButton = Ui.iconButton(host, R.drawable.ic_image, "Attach an image") { v -> menu(v) }

    private fun menu(anchor: View) {
        if (items.size >= MAX) {
            host.snack(anchor, "At most $MAX images go with one message.")
            return
        }
        val p = host.track(PopupMenu(host, anchor))
        p.menu.add(0, 1, 0, "Choose photos (up to ${MAX - items.size})")
        p.menu.add(0, 2, 1, "Take a photo")
        // The preview build only (Api.preview is null in a release APK): an invented picture, so screenshots never
        // open the phone's real photo library.
        val sample = Api.preview?.bytes("/api/upload/image?id=sample")
        if (sample != null) p.menu.add(0, 3, 2, "Sample image (preview)")
        p.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> host.pickImage(this)
                2 -> host.takePhoto(this)
                3 -> if (sample != null) {
                    val bmp = BitmapFactory.decodeByteArray(sample.second, 0, sample.second.size)
                    items.add(Item(sample.second, shrink(bmp, THUMB_SIDE)))
                    onChange()
                }
            }
            true
        }
        p.show()
    }

    /** Several picked images (1.4: the photo picker takes up to 10 at a time), in the order picked. Past MAX, the
     *  rest are left out and the owner is told. */
    fun addAll(uris: List<Uri>) {
        val room = MAX - items.size
        if (uris.size > room) host.snack(host.window.decorView, "At most $MAX images go with one message. Added ${room.coerceAtLeast(0)}.")
        Thread {
            val got = uris.take(room.coerceAtLeast(0)).mapNotNull { try { encode(host, it) } catch (e: Throwable) { null } }
            host.runOnUiThread {
                if (got.size < uris.take(room.coerceAtLeast(0)).size) host.snack(host.window.decorView, "Some images could not be read.")
                for (item in got) if (items.size < MAX) items.add(item)
                onChange()
            }
        }.start()
    }

    /** A picked or captured image: re-encoded off the main thread, then shown in the strip. */
    fun add(uri: Uri, after: (() -> Unit)? = null) {
        Thread {
            val item = try { encode(host, uri) } catch (e: Throwable) { null }
            after?.invoke()
            host.runOnUiThread {
                if (item == null) {
                    host.snack(host.window.decorView, "That image could not be read.")
                } else if (items.size < MAX) {
                    items.add(item)
                    onChange()
                }
            }
        }.start()
    }

    /** A row of thumbnails, each with a remove button; gone while nothing is attached. */
    fun strip(): View {
        val row = Ui.hbox(host)
        val scroller = HorizontalScrollView(host).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
            visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
            setPadding(0, Ui.dp(host, 6), 0, Ui.dp(host, 2))
        }
        for ((i, item) in items.withIndex()) {
            val cell = FrameLayout(host)
            cell.addView(thumbView(host, item.thumb, 72).apply {
                contentDescription = "Attached image ${i + 1}"
            }, FrameLayout.LayoutParams(Ui.dp(host, 72), Ui.dp(host, 72), Gravity.BOTTOM or Gravity.START))
            val pal = Palette(host)
            cell.addView(Ui.iconButton(host, R.drawable.ic_close, "Remove image ${i + 1}") {
                items.remove(item)
                onChange()
            }.apply {
                minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
                insetTop = 0; insetBottom = 0
                iconSize = Ui.dp(host, 18)
                iconPadding = 0
                setPadding(0, 0, 0, 0)
                iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
                iconTint = Ui.tint(pal.ink)
                backgroundTintList = Ui.tint(pal.cardHigh)
            }, FrameLayout.LayoutParams(Ui.dp(host, 32), Ui.dp(host, 32), Gravity.TOP or Gravity.END))
            row.addView(cell, LinearLayout.LayoutParams(Ui.dp(host, 88), Ui.dp(host, 88)).apply {
                marginEnd = Ui.dp(host, 4)
            })
        }
        return scroller
    }

    /**
     * Uploads each image not yet on the laptop. Blocking: call off the main thread. Returns the laptop's ids, in
     * order, or throws Api.Failed with a sentence to show.
     */
    fun upload(list: List<Item>): List<String> {
        for (item in list) {
            if (item.id != null) continue
            val (code, json) = host.api.postBytes("/api/upload", item.jpeg, "image/jpeg", 90)
            if (code != 200 || json.optString("id").isBlank()) {
                throw Api.Failed(json.optString("text").ifBlank {
                    if (code == 404) "The laptop is still on the older server. Try again once it updates."
                    else "The image did not upload (HTTP $code)."
                }, code, json)
            }
            item.id = json.optString("id")
            item.path = json.optString("path").ifBlank { null }
        }
        return list.mapNotNull { it.id }
    }

    /** upload, then the laptop's path for each image (1.5.7). Throws Api.Failed when the laptop gives no path. */
    fun uploadPaths(list: List<Item>): List<String> {
        list.forEach { if (it.path == null) it.id = null }   // sent to an older server: upload again for its path
        upload(list)
        return list.map { it.path ?: throw Api.Failed("The laptop is still on the older server. Try again once it updates.", 0, org.json.JSONObject()) }
    }

    companion object {
        /** Images with one message (1.4, the owner, Dec 10 2026: "Allow attaching multiple photos at a time"). */
        const val MAX = 10
        private const val LONG_SIDE = 2560
        private const val THUMB_SIDE = 240

        /** Decode (turned upright by ImageDecoder), shrink to LONG_SIDE, re-encode as JPEG with no metadata. */
        fun encode(c: Context, uri: Uri): Item {
            val src = ImageDecoder.createSource(c.contentResolver, uri)
            val bmp = ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val w = info.size.width
                val h = info.size.height
                val scale = minOf(1.0, LONG_SIDE.toDouble() / maxOf(w, h))
                if (scale < 1.0) decoder.setTargetSize(maxOf(1, (w * scale).toInt()), maxOf(1, (h * scale).toInt()))
            }
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)   // Bitmap.compress writes no EXIF: nothing carried
            val thumb = shrink(bmp, THUMB_SIDE)
            if (thumb !== bmp) bmp.recycle()
            return Item(out.toByteArray(), thumb)
        }

        fun shrink(bmp: Bitmap, side: Int): Bitmap {
            val scale = minOf(1.0, side.toDouble() / maxOf(bmp.width, bmp.height))
            if (scale >= 1.0) return bmp
            return Bitmap.createScaledBitmap(bmp, maxOf(1, (bmp.width * scale).toInt()), maxOf(1, (bmp.height * scale).toInt()), true)
        }

        fun thumbView(c: Context, bmp: Bitmap?, sizeDp: Int): ImageView = ImageView(c).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            background = Palette(c).rounded(Palette(c).cardHigh, Ui.dpf(c, 12f))
            if (bmp != null) setImageBitmap(bmp)
            minimumWidth = Ui.dp(c, sizeDp)
            minimumHeight = Ui.dp(c, sizeDp)
        }
    }
}

/**
 * Thumbnails of images already on the laptop (a CoS turn or a queued message that names them), fetched once per id
 * with the pairing cookie and kept in memory. A tap opens the full image.
 */
object Thumbs {
    private val cache = LruCache<String, Bitmap>(64)
    private val id = Regex("^\\d{8}-\\d{6}-[0-9a-f]{8}$")

    /** A row of thumbnails for these ids, aligned to the end for your own messages. */
    fun row(host: MainActivity, ids: List<String>, end: Boolean): View {
        val row = Ui.hbox(host).apply {
            gravity = if (end) Gravity.END else Gravity.START
            setPadding(0, Ui.dp(host, 4), 0, 0)
        }
        for ((i, key) in ids.filter { id.matches(it) }.take(Attachments.MAX).withIndex()) {
            val view = Attachments.thumbView(host, cache.get(key), 96).apply {
                contentDescription = "Image ${i + 1}, tap to open"
                setOnClickListener { full(host, key) }
            }
            row.addView(view, LinearLayout.LayoutParams(Ui.dp(host, 96), Ui.dp(host, 96)).apply {
                marginStart = if (i > 0) Ui.dp(host, 6) else 0
            })
            if (cache.get(key) == null) load(host, key, view)
        }
        return row
    }

    /** Local thumbnails (a message still on its way). */
    fun localRow(host: MainActivity, bitmaps: List<Bitmap>): View {
        val row = Ui.hbox(host).apply { gravity = Gravity.END; setPadding(0, Ui.dp(host, 4), 0, 0) }
        for ((i, bmp) in bitmaps.withIndex()) {
            row.addView(Attachments.thumbView(host, bmp, 96).apply { contentDescription = "Image ${i + 1}" },
                LinearLayout.LayoutParams(Ui.dp(host, 96), Ui.dp(host, 96)).apply { marginStart = if (i > 0) Ui.dp(host, 6) else 0 })
        }
        return row
    }

    private fun load(host: MainActivity, key: String, into: ImageView) {
        Thread {
            val bmp = try {
                val (_, bytes) = host.api.getBytes("/api/upload/thumb?id=$key", 2 * 1024 * 1024)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            } catch (e: Throwable) { null } ?: return@Thread   // OutOfMemoryError too (rt-001308af7ada)
            cache.put(key, bmp)
            host.runOnUiThread { into.setImageBitmap(bmp) }
        }.start()
    }

    private fun full(host: MainActivity, key: String) {
        val image = ImageView(host).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
            contentDescription = "Attached image"
            cache.get(key)?.let { setImageBitmap(it) }
        }
        val d = Dialog(host, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        d.setContentView(FrameLayout(host).apply {
            addView(image, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            setOnClickListener { d.dismiss() }
        })
        host.track(d)
        d.show()
        Thread {
            val bmp = try {
                val (_, bytes) = host.api.getBytes("/api/upload/image?id=$key", 16 * 1024 * 1024)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            } catch (e: Throwable) { null } ?: return@Thread   // OutOfMemoryError too (rt-001308af7ada)
            host.runOnUiThread { if (d.isShowing) image.setImageBitmap(bmp) }
        }.start()
    }
}
