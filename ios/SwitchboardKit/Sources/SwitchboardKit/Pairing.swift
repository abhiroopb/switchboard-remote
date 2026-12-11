import Foundation

/// A one-time pairing link from the laptop, read from its QR code, pasted, or opened as a link:
///   pmosinbox://pair?host=<laptop>.<tailnet>.ts.net&port=8443&code=ABCD2345
/// or the browser form https://<laptop>.<tailnet>.ts.net:8443/pair?code=ABCD2345.
///
/// Only Tailscale MagicDNS names (*.ts.net) over HTTPS are accepted, so a link can never point the app at a server
/// outside the tailnet. The app keeps only the host and port, never the code. Same rules as the Android app.
public struct PairLink: Equatable, Sendable {
    public let host: String
    public let port: Int
    public let code: String

    public var base: String { "https://\(host):\(port)" }
    public var shownCode: String { String(code.prefix(4)) + "-" + String(code.dropFirst(4)) }

    public init(host: String, port: Int, code: String) {
        self.host = host
        self.port = port
        self.code = code
    }

    public static func validHost(_ host: String) -> Bool {
        guard host.count <= 253, host.hasSuffix(".ts.net") else { return false }
        let labels = host.split(separator: ".", omittingEmptySubsequences: false)
        guard labels.count >= 3 else { return false }
        return labels.allSatisfy { label in
            guard (1...63).contains(label.count) else { return false }
            let chars = Array(label)
            let ok = chars.allSatisfy { ("a"..."z").contains($0) || ("0"..."9").contains($0) || $0 == "-" }
            return ok && chars.first != "-" && chars.last != "-"
        }
    }

    public static func parse(_ raw: String?) -> PairLink? {
        guard let text = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !text.isEmpty else { return nil }
        let lower = text.lowercased()
        let host: String
        let port: String
        let query: [String: String]
        if lower.hasPrefix("pmosinbox://pair?") {
            query = params(String(text.dropFirst("pmosinbox://pair?".count)))
            guard let h = query["host"] else { return nil }
            host = h
            port = query["port"] ?? "443"
        } else if lower.hasPrefix("https://") {
            let rest = text.dropFirst("https://".count)
            guard let slash = rest.firstIndex(of: "/") else { return nil }
            let authority = rest[..<slash]
            let path = rest[slash...]
            guard path.hasPrefix("/pair?") else { return nil }
            if let colon = authority.lastIndex(of: ":") {
                host = String(authority[..<colon])
                port = String(authority[authority.index(after: colon)...])
            } else {
                host = String(authority)
                port = "443"
            }
            query = params(String(path.dropFirst("/pair?".count)))
        } else {
            return nil
        }
        var clean = host.lowercased()
        while clean.hasSuffix(".") { clean.removeLast() }
        guard validHost(clean), let portNum = Int(port), (1...65535).contains(portNum) else { return nil }
        let code = String((query["code"] ?? "").uppercased().filter { ("A"..."Z").contains($0) || ("0"..."9").contains($0) })
        guard code.count == 8 else { return nil }
        return PairLink(host: clean, port: portNum, code: code)
    }

    private static func params(_ query: String) -> [String: String] {
        var out: [String: String] = [:]
        for part in query.split(separator: "&") {
            guard let eq = part.firstIndex(of: "="), eq != part.startIndex else { continue }
            let key = String(part[..<eq])
            let value = String(part[part.index(after: eq)...]).replacingOccurrences(of: "+", with: " ")
            guard let decoded = value.removingPercentEncoding else { continue }
            out[key] = decoded
        }
        return out
    }
}

/// The paired laptop as the app keeps it: host and port only.
public struct Laptop: Equatable, Codable, Sendable {
    public var host: String
    public var port: Int

    public init(host: String, port: Int) {
        self.host = host
        self.port = port
    }

    public var base: String { "https://\(host):\(port)" }
    /// The laptop's wmux Remote Console: the same tailnet name on the default https port.
    public var wmuxBase: String { "https://\(host)" }
}

/// The inbox cookie, read from a Set-Cookie header. Only native requests to the inbox port ever carry it.
public enum InboxCookie {
    public static let name = "__Host-pmos_inbox"

    public static func value(in header: String?) -> String? {
        guard let header else { return nil }
        for part in header.split(separator: ";") {
            let p = part.trimmingCharacters(in: .whitespaces)
            if p.hasPrefix(name + "=") {
                let v = String(p.dropFirst(name.count + 1))
                return (!v.isEmpty && v.count <= 200) ? v : nil
            }
        }
        return nil
    }
}

/// True when every address the host resolves to is a Tailscale address (100.64.0.0/10 or fd7a:115c:a1e0::/48). A Funnel
/// name in someone else's tailnet resolves to public relay addresses, so it fails this check.
public func tailnetOnly(_ addresses: [[UInt8]]) -> Bool {
    !addresses.isEmpty && addresses.allSatisfy { a in
        switch a.count {
        case 4: return a[0] == 100 && (a[1] & 0xc0) == 64
        case 16: return a[0] == 0xfd && a[1] == 0x7a && a[2] == 0x11 && a[3] == 0x5c && a[4] == 0xa1 && a[5] == 0xe0
        default: return false
        }
    }
}

/// The sentences the app shows for the laptop's answers, the same wording as the Android app.
public enum LaptopText {
    public static let notPaired = "Not paired. Open Settings and pair again."
    public static let unreachable = "Cannot reach the laptop. Is Tailscale on?"
    public static let reconnecting = "Reconnecting…"

    /// A refusal from the laptop. A 403 names which tailnet check failed.
    public static func failed(code: Int, why: String?) -> String {
        switch code {
        case 404: return "The laptop is still on the older Switchboard server. It updates on its own shortly."
        case 403:
            switch why {
            case "no tailnet name": return "The laptop could not read its Tailscale name. It tries again on its own."
            case "no Tailscale login": return "Tailscale did not say who this device is. Check that Tailscale is on and signed in."
            case "wrong host": return "This device uses an old laptop address. Pair again from Settings."
            default: return "The laptop refused the request (HTTP 403). It tries again on its own."
            }
        case 500...: return "The laptop is busy (HTTP \(code)). It tries again on its own."
        default: return "The laptop answered HTTP \(code)."
        }
    }

    /// Why /pair did not pair, read from the page the laptop sent back.
    public static func pairFailure(page: String, code: Int) -> String {
        if page.contains("expired") { return "That code expired. Run the pair command again on the laptop." }
        if page.contains("not right") { return "That code was not right." }
        if page.contains("No pairing is waiting") { return "No pairing is waiting on the laptop. Run the pair command first." }
        return "The laptop did not pair (HTTP \(code))."
    }

    /// Where a CoS message got to, from /api/cos/send's `state`.
    public enum CosSend: Equatable, Sendable {
        case delivered, inCos, unconfirmed
        case failed(String)
    }

    public static func cosSend(code: Int, state: String, text: String) -> CosSend {
        switch state {
        case "accepted", "queued": return .delivered
        case "delivered": return .inCos
        case "unconfirmed": return .unconfirmed
        case "full": return .failed("Ten messages are already waiting. Try again once CoS catches up.")
        case "refused": return .failed(text.isEmpty ? "Not sent." : text)
        default: return .failed("Not sent (HTTP \(code)).")
        }
    }
}

/// The path for one turn of a long-polled feed: no version on a fresh start (answered at once), else the last version
/// and a 25-second hold.
public func feedPath(_ path: String, version: String) -> String {
    let sep = path.contains("?") ? "&" : "?"
    let wait = version.isEmpty ? 0 : 25
    let v = version.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? ""
    return "\(path)\(sep)v=\(v)&wait=\(wait)"
}

/// A query value, encoded the way the laptop's handlers read it.
public func queryValue(_ s: String) -> String {
    var allowed = CharacterSet.alphanumerics
    allowed.insert(charactersIn: "-._~")
    return s.addingPercentEncoding(withAllowedCharacters: allowed) ?? ""
}
