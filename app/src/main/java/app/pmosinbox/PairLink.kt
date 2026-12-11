package app.pmosinbox

import java.net.URLDecoder

/**
 * A one-time pairing link from the laptop, read from its QR code or opened as a link:
 *   pmosinbox://pair?host=<laptop>.<tailnet>.ts.net&port=8443&code=ABCD2345
 * or the browser form https://<laptop>.<tailnet>.ts.net:8443/pair?code=ABCD2345.
 *
 * Only Tailscale MagicDNS names (*.ts.net) over HTTPS are accepted, so a link can never point the app at a
 * server outside the tailnet. The code is good for 10 minutes and 5 tries on the laptop side; the app keeps
 * only the host and port, never the code.
 */
data class PairLink(val host: String, val port: Int, val code: String) {
    val base: String get() = "${scheme(host)}://$host:$port"
    val pairUrl: String get() = "$base/pair?code=$code"
    val shownCode: String get() = code.substring(0, 4) + "-" + code.substring(4)

    companion object {
        private val HOST = Regex("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)*\\.ts\\.net$")

        fun validHost(host: String): Boolean = host.length <= 253 && HOST.matches(host)

        fun parse(raw: String?): PairLink? {
            val text = raw?.trim() ?: return null
            val app = "pmosinbox://pair?"
            val (host, port, query) = when {
                text.startsWith(app, ignoreCase = true) -> {
                    val q = params(text.substring(app.length))
                    Triple(q["host"] ?: return null, q["port"] ?: "443", q)
                }
                text.startsWith("https://", ignoreCase = true) -> {
                    val rest = text.substring("https://".length)
                    val slash = rest.indexOf('/')
                    if (slash < 0) return null
                    val authority = rest.substring(0, slash)
                    val path = rest.substring(slash)
                    if (!path.startsWith("/pair?")) return null
                    val colon = authority.lastIndexOf(':')
                    val h = if (colon >= 0) authority.substring(0, colon) else authority
                    val p = if (colon >= 0) authority.substring(colon + 1) else "443"
                    Triple(h, p, params(path.substring("/pair?".length)))
                }
                else -> return null
            }
            val cleanHost = host.lowercase().trimEnd('.')
            if (!validHost(cleanHost) && !sandboxHost(cleanHost)) return null
            val portNum = port.toIntOrNull() ?: return null
            if (portNum !in 1..65535) return null
            val code = (query["code"] ?: "").uppercase().filter { it in 'A'..'Z' || it in '0'..'9' }
            if (code.length != 8) return null
            return PairLink(cleanHost, portNum, code)
        }

        private fun params(query: String): Map<String, String> = query.split('&').mapNotNull { part ->
            val i = part.indexOf('=')
            if (i <= 0) null else try {
                part.substring(0, i) to URLDecoder.decode(part.substring(i + 1), "UTF-8")
            } catch (e: IllegalArgumentException) {
                null
            }
        }.toMap()
    }
}

/** True when every address the host resolves to is a Tailscale address (100.64.0.0/10 or fd7a:115c:a1e0::/48).
 *  A Funnel name in someone else's tailnet resolves to public relay addresses, so it fails this check. */
fun tailnetOnly(addresses: List<ByteArray>): Boolean = addresses.isNotEmpty() && addresses.all { a ->
    when (a.size) {
        4 -> (a[0].toInt() and 0xff) == 100 && (a[1].toInt() and 0xc0) == 64
        16 -> (a[0].toInt() and 0xff) == 0xfd && (a[1].toInt() and 0xff) == 0x7a && (a[2].toInt() and 0xff) == 0x11 &&
            (a[3].toInt() and 0xff) == 0x5c && (a[4].toInt() and 0xff) == 0xa1 && (a[5].toInt() and 0xff) == 0xe0
        else -> false
    }
}
