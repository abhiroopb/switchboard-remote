package app.pmosinbox

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.URLDecoder

/**
 * Share and hand-off for the viewer (1.5.4). The laptop decides what may be shared (`/api/files/share`, the same
 * rules as the viewer): a note goes out as its text, an image or PDF as the file, a compare page as its images.
 * Files are copied to cache/shared, offered through the app's FileProvider with read access for the chosen app only,
 * and removed an hour later (checked at each app start and each new share).
 */
object Share {

    const val DIR = "shared"
    private const val KEEP_MS = 60 * 60 * 1000L

    /** The `ref` a viewer page was opened with (`/view?ref=…` or `/file?ref=…`), or null. */
    fun refOf(pathOrUrl: String?): String? {
        val q = pathOrUrl?.substringAfter('?', "") ?: return null
        val raw = q.split('&').firstOrNull { it.startsWith("ref=") }?.removePrefix("ref=") ?: return null
        return try { URLDecoder.decode(raw, "UTF-8").ifBlank { null } } catch (e: Exception) { null }
    }

    /** A file name safe for the cache folder: letters, digits, dot, dash and underscore only. */
    fun safeName(name: String, fallback: String): String {
        val clean = name.substringAfterLast('/').substringAfterLast('\\').replace(Regex("[^A-Za-z0-9._-]"), "_").trim('.', '_')
        return clean.take(120).ifBlank { fallback }
    }

    fun cleanup(activity: Activity, all: Boolean = false) {
        val now = System.currentTimeMillis()
        File(activity.cacheDir, DIR).listFiles()?.forEach { if (all || now - it.lastModified() > KEEP_MS) it.deleteRecursively() }
    }

    fun uriFor(activity: Activity, file: File): Uri =
        FileProvider.getUriForFile(activity, "${activity.packageName}.camera", file)

    /** Write bytes to a fresh cache file the share sheet or a PDF app can read. */
    fun cacheFile(activity: Activity, name: String, bytes: ByteArray): File {
        cleanup(activity)
        val dir = File(activity.cacheDir, DIR).apply { mkdirs() }
        val sub = File(dir, System.nanoTime().toString()).apply { mkdirs() }
        return File(sub, name).apply { writeBytes(bytes) }
    }

    /** Ask the laptop what to share for this ref, then open the share sheet. Network off the main thread. */
    fun share(activity: Activity, api: Api, ref: String) {
        Toast.makeText(activity, "Getting it from the laptop…", Toast.LENGTH_SHORT).show()
        Thread {
            val got: JSONObject? = try { api.getJson("/api/files/share?ref=" + enc(ref), 30) } catch (e: Api.Failed) {
                if (e.code == 404) JSONObject().put("kind", "old") else null
            } catch (e: Exception) { null }
            val kind = got?.optString("kind") ?: ""
            if (kind == "note") {
                val title = got!!.optString("title")
                val text = got.optString("text")
                activity.runOnUiThread {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_SUBJECT, title).putExtra(Intent.EXTRA_TEXT, text)
                    start(activity, Intent.createChooser(send, "Share $title"))
                }
                return@Thread
            }
            if (kind in setOf("image", "pdf", "compare")) {
                val files = got!!.optJSONArray("files")
                val uris = ArrayList<Uri>()
                var mime = ""
                for (n in 0 until (files?.length() ?: 0)) {
                    val f = files!!.getJSONObject(n)
                    val url = f.optString("url")
                    if (!url.startsWith("/file?")) continue
                    val bytes = try { api.getBytes(url).second } catch (e: Exception) { null } ?: continue
                    // A full disk or a bad name skips that file instead of crashing the app (rt-001308af7ada).
                    val file = try { cacheFile(activity, safeName(f.optString("name"), "file-$n"), bytes) } catch (e: Exception) { null } ?: continue
                    uris.add(uriFor(activity, file))
                    val m = f.optString("mime", "application/octet-stream")
                    mime = if (mime.isEmpty() || mime == m) m else if (mime.startsWith("image/") && m.startsWith("image/")) "image/*" else "*/*"
                }
                activity.runOnUiThread {
                    if (uris.isEmpty()) { toast(activity, "Nothing here can be shared."); return@runOnUiThread }
                    val send = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
                    else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                    send.type = mime
                    send.clipData = ClipData.newRawUri("", uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
                    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    start(activity, Intent.createChooser(send, "Share").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                }
                return@Thread
            }
            activity.runOnUiThread {
                toast(activity, when (kind) {
                    "refused" -> "Not available on the phone"
                    "old" -> "The laptop is still on the older Switchboard server. It updates on its own shortly."
                    else -> "Cannot reach the laptop to share it."
                })
            }
        }.start()
    }

    /** Hand a PDF to the phone's own PDF viewer. False when no app takes it (the in-app viewer shows it instead). */
    /** Write the PDF for the phone's PDF app. Disk work: call it off the main thread. */
    fun pdfFile(activity: Activity, name: String, bytes: ByteArray): File =
        cacheFile(activity, safeName(name, "document.pdf").let { if (it.lowercase().endsWith(".pdf")) it else "$it.pdf" }, bytes)

    /** Hand a written PDF to the phone's PDF app (main thread). False, and the copy removed, when no app takes it. */
    fun openPdf(activity: Activity, file: File): Boolean {
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(uriFor(activity, file), "application/pdf")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
        return try {
            activity.startActivity(view)
            true
        } catch (e: Exception) {
            file.delete()
            false
        }
    }

    private fun start(activity: Activity, intent: Intent) {
        try { activity.startActivity(intent) } catch (e: Exception) { toast(activity, "No app to share it with.") }
    }

    private fun toast(activity: Activity, text: String) = Toast.makeText(activity, text, Toast.LENGTH_SHORT).show()

    private fun enc(s: String): String = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}
