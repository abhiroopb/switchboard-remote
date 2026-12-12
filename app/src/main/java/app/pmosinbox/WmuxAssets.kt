package app.pmosinbox

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * wmux's phone-page scripts with the terminal's line limit raised (1.5.7, rt-32c7f3a31907; Js.raiseScrollback).
 * Runs on the WebView's request thread for requests already checked to be on the paired laptop's wmux origin.
 * Each script is fetched once with the page's own cookie and kept in the app's cache under its hashed name, so the
 * page costs no more data on mobile than before. Anything unexpected returns null and the WebView loads the script
 * itself, unchanged.
 */
object WmuxAssets {
    private const val MAX_BYTES = 8 * 1024 * 1024
    private const val KEEP = 8
    private const val DIR_PREFIX = "wmux-assets-"

    fun patched(context: Context, request: WebResourceRequest): WebResourceResponse? {
        if (!request.method.equals("GET", ignoreCase = true)) return null
        val name = WmuxLogic.assetName(request.url.path) ?: return null
        return try {
            val dir = File(context.cacheDir, "$DIR_PREFIX${Js.SCROLLBACK}").apply { mkdirs() }
            val cached = File(dir, name)
            // A kept copy is used only while it still carries the raised limit; anything else is fetched again.
            val kept = if (cached.isFile && cached.length() > 0) cached.readBytes().takeIf { WmuxLogic.isPatched(it) } else null
            val bytes = kept ?: fetch(request)?.also { body ->
                if (WmuxLogic.isPatched(body)) keep(dir, cached, body)   // an unpatched script is served, never kept
            } ?: return null
            WebResourceResponse("text/javascript", "utf-8", 200, "OK",
                mapOf("Cache-Control" to "no-cache", "X-Content-Type-Options" to "nosniff"), ByteArrayInputStream(bytes))
        } catch (e: Exception) {
            null
        }
    }

    /** Drops every kept script (Forget this laptop). */
    fun clear(context: Context) {
        context.cacheDir.listFiles()?.filter { it.isDirectory && it.name.startsWith(DIR_PREFIX) }?.forEach { it.deleteRecursively() }
    }

    /** Written to a temp file of its own, synced, then renamed, so a reader never sees half a script. */
    private fun keep(dir: File, cached: File, body: ByteArray) {
        val tmp = File.createTempFile(cached.name, ".part", dir)
        try {
            java.io.FileOutputStream(tmp).use { out -> out.write(body); out.fd.sync() }
            if (!tmp.renameTo(cached)) tmp.delete()
        } finally {
            if (tmp.exists()) tmp.delete()
        }
        prune(dir)
    }

    /** The script as wmux serves it, patched; null on any failure (the WebView then loads it itself). */
    private fun fetch(request: WebResourceRequest): ByteArray? {
        val url = request.url.toString()
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            for ((k, v) in request.requestHeaders) {
                if (k.equals("Accept-Encoding", true) || k.equals("Range", true) || k.equals("Cookie", true)) continue
                conn.setRequestProperty(k, v)
            }
            CookieManager.getInstance().getCookie(url)?.let { conn.setRequestProperty("Cookie", it) }
            if (conn.responseCode != 200) return null
            val type = conn.contentType.orEmpty().lowercase()
            if (!type.contains("javascript")) return null
            val raw = conn.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > MAX_BYTES) return null
                }
                out.toByteArray()
            }
            val text = raw.toString(Charsets.UTF_8)
            return (Js.raiseScrollback(text) ?: text).toByteArray(Charsets.UTF_8)
        } finally {
            conn.disconnect()
        }
    }

    private fun prune(dir: File) {
        val files = dir.listFiles()?.filter { !it.name.endsWith(".part") }?.sortedByDescending { it.lastModified() } ?: return
        files.drop(KEEP).forEach { it.delete() }
    }
}
