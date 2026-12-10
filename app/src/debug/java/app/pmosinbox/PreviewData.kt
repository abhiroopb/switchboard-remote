package app.pmosinbox

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * The preview build's invented sample data (debug builds only; never in a release APK). Every name and ask here is
 * made up, for screenshots and design review without a laptop.
 */
object PreviewData {
    @JvmStatic
    fun install(context: Context) {
        val prefs = Prefs(context)
        prefs.host = "laptop.example-tailnet.ts.net"
        prefs.paired = true
        prefs.inboxCookie = "preview"
        prefs.lockEnabled = false
        prefs.lastOkAt = System.currentTimeMillis()
        Api.preview = object : Api.Preview {
            override fun get(path: String): JSONObject = when {
                path.startsWith("/api/inbox") -> inbox()
                path.startsWith("/api/cos") -> cos()
                path.startsWith("/api/workers") -> workers()
                path.startsWith("/api/workstreams") -> JSONObject().put("workstreams", JSONArray()
                    .put(ws("trip-planning", "🧳", "Trip Planning")).put(ws("garden", "🌱", "Garden Watering"))
                    .put(ws("reading-list", "📚", "Reading List")).put(ws("bike-repair", "🛠️", "Bike Repair")))
                path.startsWith("/api/worker?") -> JSONObject().put("status", "Running for 12 min")
                    .put("report", "**Done.** Booked the 9:40 AM train and saved the receipt in the trip folder.\n\n- Seats 14A and 14B\n- Refundable until Friday")
                    .put("messages", JSONArray().put(JSONObject().put("text", "Checking fares for Saturday morning.")))
                else -> JSONObject()
            }

            override fun post(path: String, body: JSONObject): Pair<Int, JSONObject> {
                Thread.sleep(250)
                return when {
                    path == "/api/cos/send" -> 200 to JSONObject().put("state", "accepted").put("id", "p" + System.nanoTime())
                    path.startsWith("/api/inbox/") -> 202 to JSONObject().put("state", "accepted").put("id", "j1")
                    path == "/api/workers/new" -> 202 to JSONObject().put("state", "accepted").put("id", "l1")
                    path == "/api/upload" -> 200 to JSONObject().put("state", "stored").put("id", "20261210-091500-0000000" + (System.nanoTime() % 10))
                    else -> 404 to JSONObject()
                }
            }

            override fun bytes(path: String): Pair<String, ByteArray>? =
                if (path.startsWith("/api/upload/")) "image/jpeg" to sampleImage(path.contains("thumb")) else null
        }
    }

    /** An invented picture for attached-image previews: a sky, a hill and a sun. */
    private fun sampleImage(thumb: Boolean): ByteArray {
        val w = if (thumb) 240 else 1200
        val h = if (thumb) 180 else 900
        val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp)
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        c.drawColor(0xFF9FD3F0.toInt())
        p.color = 0xFFF5C542.toInt(); c.drawCircle(w * 0.75f, h * 0.3f, h * 0.12f, p)
        p.color = 0xFF4E8A5B.toInt(); c.drawOval(-w * 0.2f, h * 0.55f, w * 0.9f, h * 1.5f, p)
        p.color = 0xFF2F6B4F.toInt(); c.drawOval(w * 0.4f, h * 0.65f, w * 1.3f, h * 1.6f, p)
        val out = java.io.ByteArrayOutputStream()
        bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, out)
        return out.toByteArray()
    }

    private fun ws(slug: String, emoji: String, name: String) = JSONObject().put("slug", slug).put("emoji", emoji).put("name", name)

    private fun opt(letter: String, label: String, sentence: String, lean: Boolean = false, effect: String = "starts a worker to continue") =
        JSONObject().put("letter", letter).put("label", label).put("sentence", sentence)
            .put("reply", "Go with ($letter): $sentence").put("lean", lean).put("default", false).put("record_only", false).put("effect", effect)

    private fun item(key: String, kind: String, emoji: String, name: String, ask: String, age: String, options: JSONArray,
                     context: String = "") = JSONObject().put("key", key).put("version", "v1").put("kind", kind)
        .put("emoji", emoji).put("workstream_name", name).put("ask", ask).put("summary", ask).put("context", context)
        .put("note", "").put("age", age).put("state", if (kind == "followup") "step for you" else "blocked").put("tab", "")
        .put("continues", false).put("options", options).put("dismissable", kind == "followup")

    private fun inbox() = JSONObject().put("version", "p1")
        .put("asks", JSONArray()
            .put(item("a1", "question", "🧳", "Trip Planning", "Which train should it book for Saturday?", "8 min ago",
                JSONArray().put(opt("a", "9:40 AM", "Book the 9:40 AM train, arriving 12:05 PM", lean = true))
                    .put(opt("b", "11:10 AM", "Book the 11:10 AM train, arriving 1:30 PM"))
                    .put(opt("c", "Wait", "Hold off until the weather is clearer", effect = "records the answer only")),
                "Both trains have two seats together. The earlier one is **12% cheaper** and leaves time for lunch."))
            .put(item("a2", "question", "🌱", "Garden Watering", "Water the back beds tonight, or skip for the forecast rain?", "35 min ago",
                JSONArray().put(opt("a", "Water tonight", "Run the back beds for 15 minutes at 8 PM"))
                    .put(opt("b", "Skip", "Skip tonight and check the rain gauge tomorrow", lean = true)))))
        .put("steps", JSONArray()
            .put(item("s1", "followup", "🛠️", "Bike Repair", "Drop the bike at the shop before Thursday noon.", "2 h ago", JSONArray())))
        .put("later", JSONArray()
            .put(item("s2", "followup", "📚", "Reading List", "Return the two library books by Saturday.", "1 day ago", JSONArray()))
            .put(item("s3", "followup", "🌱", "Garden Watering", "Check the drip timer battery.", "2 days ago", JSONArray())))
        .put("later_line", "2 steps for later, on your to-do list")
        .put("answers", JSONArray().put(JSONObject().put("id", "j0").put("key", "x0").put("state", "sent").put("client_id", "")
            .put("text", "Delivered to Trip Planning: a · 9:40 AM train.").put("workstream_name", "Trip Planning").put("label", "a")))
        .put("folded", "4 older than 3 days, 2 already settled by a later answer or task").put("sent", JSONArray())

    private fun turn(role: String, text: String, min: Int) = JSONObject().put("role", role).put("text", text)
        .put("id", "t$min$role").put("at", java.time.Instant.now().minusSeconds(min * 60L).toString())

    private fun cos() = JSONObject().put("version", "c1")
        .put("status", JSONObject().put("state", "idle").put("label", "idle"))
        .put("turns", JSONArray()
            .put(turn("user", "What is still open for the trip?", 14))
            .put(turn("assistant", "Two things:\n\n1. **Train**: waiting on your pick in the Inbox.\n2. **Hotel**: booked, receipt in the trip folder.", 13))
            .put(turn("report", "🧳 Trip Planning: fares checked, two trains held until 6 PM.", 9))
            .put(turn("user", "Thanks. Start a worker to compare luggage options under 40 L.", 3))
            .put(turn("user", "This is the view from the trail head. Which bag fits the day pack rules?", 2)
                .put("images", JSONArray().put("20261210-091000-00000001")))
            .put(turn("assistant", "Started **Trip Planning** with the luggage comparison. It reports back here.", 2)))
        .put("outbox", JSONArray())

    private fun worker(emoji: String, name: String, state: String, label: String, activity: String, summary: String, age: String, cos: Boolean = false) =
        JSONObject().put("ref", "w-$name").put("emoji", emoji).put("name", name).put("state", state).put("state_label", label)
            .put("activity", activity).put("summary", summary).put("age", age).put("is_cos", cos).put("blocked_reason", "")

    private fun workers() = JSONObject().put("version", "w1").put("launches", JSONArray())
        .put("workers", JSONArray()
            .put(worker("🧭", "CoS", "idle", "Idle", "", "Planning and routing", "6 h", cos = true))
            .put(worker("🧳", "Trip Planning", "working", "Running", "Comparing luggage under 40 L", "Luggage options for Saturday", "3 min"))
            .put(worker("🌱", "Garden Watering", "blocked", "Waiting on you", "", "Tonight's watering, rain in the forecast", "35 min"))
            .put(worker("📚", "Reading List", "idle", "Idle", "", "Summaries of three saved articles", "1 h")))
}
