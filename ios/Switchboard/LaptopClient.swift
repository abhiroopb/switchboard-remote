import Foundation
import Security
import SwitchboardKit

/// Native calls to the paired laptop's inbox port, the same calls the Android app makes. Only the paired origin (https,
/// the paired tailnet host and port) is ever asked; redirects are never followed; the pairing cookie lives in the
/// Keychain and goes only on these requests, never into a web view.
enum LaptopError: Error {
    case unpaired
    case failed(code: Int, why: String?)
    case unreachable

    var text: String {
        switch self {
        case .unpaired: LaptopText.notPaired
        case .failed(let code, let why): LaptopText.failed(code: code, why: why)
        case .unreachable: LaptopText.unreachable
        }
    }
}

final class LaptopClient: Sendable {
    let laptop: Laptop
    private let cookie: String
    private let session: URLSession

    init(laptop: Laptop, cookie: String) {
        self.laptop = laptop
        self.cookie = cookie
        let config = URLSessionConfiguration.ephemeral
        config.httpCookieStorage = nil
        config.httpShouldSetCookies = false
        config.urlCache = nil
        config.requestCachePolicy = .reloadIgnoringLocalAndRemoteCacheData
        config.timeoutIntervalForRequest = 45
        config.waitsForConnectivity = false
        session = URLSession(configuration: config, delegate: NoRedirects.shared, delegateQueue: nil)
    }

    private func request(_ path: String, timeout: TimeInterval) throws -> URLRequest {
        guard path.hasPrefix("/"), let url = URL(string: laptop.base + path) else { throw LaptopError.unreachable }
        var r = URLRequest(url: url, timeoutInterval: timeout)
        r.setValue("\(InboxCookie.name)=\(cookie)", forHTTPHeaderField: "Cookie")
        r.setValue("application/json", forHTTPHeaderField: "Accept")
        // Only the zone name, so reminders follow the owner when he travels; never a location.
        r.setValue(TimeZone.current.identifier, forHTTPHeaderField: "X-Switchboard-TZ")
        return r
    }

    private func send(_ r: URLRequest) async throws -> (Int, Data) {
        let (data, response): (Data, URLResponse)
        do {
            (data, response) = try await session.data(for: r)
        } catch is CancellationError {
            throw CancellationError()
        } catch let e as URLError where e.code == .cancelled {
            throw CancellationError()
        } catch {
            throw LaptopError.unreachable
        }
        let code = (response as? HTTPURLResponse)?.statusCode ?? 0
        if code == 401 { throw LaptopError.unpaired }
        return (code, data)
    }

    /// GET a JSON feed or detail. A refusal carries the laptop's reason.
    func get<T: Decodable>(_ path: String, _ type: T.Type, timeout: TimeInterval = 40) async throws -> T {
        let (code, data) = try await send(request(path, timeout: timeout))
        guard code == 200 else {
            let why = (try? JSONDecoder().decode(LaptopReply.self, from: data))?.why
            throw LaptopError.failed(code: code, why: why)
        }
        do { return try JSONDecoder().decode(T.self, from: data) } catch { throw LaptopError.failed(code: 200, why: nil) }
    }

    /// POST JSON with the app header and this origin, which the laptop requires for every app write.
    func post(_ path: String, _ body: [String: Any], timeout: TimeInterval = 20) async throws -> (Int, LaptopReply) {
        var r = try request(path, timeout: timeout)
        r.httpMethod = "POST"
        r.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        r.setValue("1", forHTTPHeaderField: "X-PMOS-App")
        r.setValue(laptop.base, forHTTPHeaderField: "Origin")
        r.httpBody = try JSONSerialization.data(withJSONObject: body)
        let (code, data) = try await send(r)
        return (code, (try? JSONDecoder().decode(LaptopReply.self, from: data)) ?? LaptopReply())
    }

    /// Pairs with the one-time code the way the laptop's own /pair form sends it. Returns the cookie, or the reason
    /// to show. The host must resolve to Tailscale addresses only.
    static func pair(_ link: PairLink) async -> Result<String, PairFailure> {
        guard await resolvesToTailnet(link.host) else {
            return .failure(PairFailure(text: "That name is not on your tailnet. Turn Tailscale on and try again."))
        }
        guard let url = URL(string: link.base + "/pair") else { return .failure(PairFailure(text: "That link is not a pairing link.")) }
        var r = URLRequest(url: url, timeoutInterval: 30)
        r.httpMethod = "POST"
        r.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        r.setValue(link.base, forHTTPHeaderField: "Origin")
        r.httpBody = Data("code=\(queryValue(link.code))".utf8)
        let config = URLSessionConfiguration.ephemeral
        config.httpCookieStorage = nil
        config.httpShouldSetCookies = false
        let session = URLSession(configuration: config, delegate: NoRedirects.shared, delegateQueue: nil)
        do {
            let (data, response) = try await session.data(for: r)
            let http = response as? HTTPURLResponse
            let code = http?.statusCode ?? 0
            let header = http?.value(forHTTPHeaderField: "Set-Cookie")
            if code == 303, let value = InboxCookie.value(in: header) { return .success(value) }
            return .failure(PairFailure(text: LaptopText.pairFailure(page: String(decoding: data, as: UTF8.self), code: code)))
        } catch {
            return .failure(PairFailure(text: "Cannot reach the laptop. Is Tailscale on?"))
        }
    }

    /// Every address the name resolves to must be a Tailscale address, so a public name can never stand in.
    static func resolvesToTailnet(_ host: String) async -> Bool {
        await Task.detached {
            var hints = addrinfo()
            hints.ai_socktype = SOCK_STREAM
            var result: UnsafeMutablePointer<addrinfo>?
            guard getaddrinfo(host, nil, &hints, &result) == 0, let first = result else { return false }
            defer { freeaddrinfo(first) }
            var addresses: [[UInt8]] = []
            var p: UnsafeMutablePointer<addrinfo>? = first
            while let ai = p {
                if ai.pointee.ai_family == AF_INET, let sa = ai.pointee.ai_addr {
                    let a = sa.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { $0.pointee.sin_addr }
                    addresses.append(withUnsafeBytes(of: a) { Array($0) })
                } else if ai.pointee.ai_family == AF_INET6, let sa = ai.pointee.ai_addr {
                    let a = sa.withMemoryRebound(to: sockaddr_in6.self, capacity: 1) { $0.pointee.sin6_addr }
                    addresses.append(withUnsafeBytes(of: a) { Array($0) })
                }
                p = ai.pointee.ai_next
            }
            return tailnetOnly(addresses)
        }.value
    }
}

struct PairFailure: Error {
    let text: String
}

/// The laptop answers /pair with a 303 that sets the cookie; nothing is followed, there or anywhere else.
final class NoRedirects: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    static let shared = NoRedirects()

    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest) async -> URLRequest? {
        nil
    }
}

/// Where the laptop is (UserDefaults) and the pairing cookie (Keychain, this device only).
enum Pairing {
    private static let laptopKey = "pairing.laptop"
    private static let service = "app.pmosinbox.ios"
    private static let account = "inbox-cookie"

    static func load() -> (Laptop, String)? {
        guard let data = UserDefaults.standard.data(forKey: laptopKey),
              let laptop = try? JSONDecoder().decode(Laptop.self, from: data),
              let cookie = readCookie() else { return nil }
        return (laptop, cookie)
    }

    static func save(_ laptop: Laptop, cookie: String) -> Bool {
        guard writeCookie(cookie), let data = try? JSONEncoder().encode(laptop) else { return false }
        UserDefaults.standard.set(data, forKey: laptopKey)
        return true
    }

    static func forget() {
        UserDefaults.standard.removeObject(forKey: laptopKey)
        SecItemDelete(query() as CFDictionary)
    }

    private static func query() -> [String: Any] {
        [kSecClass as String: kSecClassGenericPassword,
         kSecAttrService as String: service,
         kSecAttrAccount as String: account]
    }

    private static func readCookie() -> String? {
        var q = query()
        q[kSecReturnData as String] = true
        q[kSecMatchLimit as String] = kSecMatchLimitOne
        var out: CFTypeRef?
        guard SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess, let data = out as? Data else { return nil }
        return String(data: data, encoding: .utf8)
    }

    private static func writeCookie(_ value: String) -> Bool {
        SecItemDelete(query() as CFDictionary)
        var q = query()
        q[kSecValueData as String] = Data(value.utf8)
        q[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        return SecItemAdd(q as CFDictionary, nil) == errSecSuccess
    }
}
