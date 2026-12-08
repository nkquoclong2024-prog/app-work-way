import CryptoKit
import Foundation
import Security

enum IosOAuthFlowError: Error, Equatable {
    case entropyUnavailable
    case cancelled
    case invalidState
    case missingAuthorizationCode
    case providerError(code: String)
    case invalidConfiguration
    case tokenExchangeFailed
    case missingIdToken
}

struct IosPkcePair: Equatable {
    let verifier: String
    let challenge: String
}

/// Pure Swift cryptographic nonce and RFC 7636 S256 PKCE helpers backed by `Security` & `CryptoKit`.
enum IosOAuthNonceHelper {
    static func base64UrlEncode(_ data: Data) -> String {
        data.base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }

    static func generateRawNonce(byteCount: Int = 32) throws -> String {
        guard byteCount > 0 else {
            throw IosOAuthFlowError.entropyUnavailable
        }
        var bytes = [UInt8](repeating: 0, count: byteCount)
        let status = SecRandomCopyBytes(kSecRandomDefault, byteCount, &bytes)
        guard status == errSecSuccess else {
            throw IosOAuthFlowError.entropyUnavailable
        }
        return base64UrlEncode(Data(bytes))
    }

    static func sha256Hex(_ input: String) -> String {
        let digest = SHA256.hash(data: Data(input.utf8))
        return digest.map { String(format: "%02x", $0) }.joined()
    }

    static func pkceS256Challenge(for verifier: String) -> String {
        let digest = SHA256.hash(data: Data(verifier.utf8))
        return base64UrlEncode(Data(digest))
    }

    static func generatePkcePair() throws -> IosPkcePair {
        let verifier = try generateRawNonce(byteCount: 32)
        let challenge = pkceS256Challenge(for: verifier)
        return IosPkcePair(verifier: verifier, challenge: challenge)
    }
}

/// Pure Swift Google OAuth 2.0 Authorization Code + S256 PKCE protocol helpers (zero third-party SPM).
enum IosGoogleOAuthPkceHelper {
    static let authorizationEndpoint = "https://accounts.google.com/o/oauth2/v2/auth"
    static let tokenEndpoint = "https://oauth2.googleapis.com/token"

    private static let googleClientSuffix = ".apps.googleusercontent.com"
    private static let schemeSafeCharacters = CharacterSet(
        charactersIn: "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789.-_"
    )
    private static let formUnreservedCharacters = CharacterSet(
        charactersIn: "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"
    )

    static func reversedClientIdScheme(for clientId: String) -> String? {
        let trimmed = clientId.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, !(trimmed.hasPrefix("$(") && trimmed.hasSuffix(")")) else {
            return nil
        }
        let lower = trimmed.lowercased()
        guard lower.hasSuffix(googleClientSuffix) else {
            return nil
        }
        if lower.contains("replace-with-")
            || lower.contains("dev-")
            || lower.contains("placeholder")
            || lower.contains("example") {
            return nil
        }
        let prefixEndIndex = trimmed.index(trimmed.endIndex, offsetBy: -googleClientSuffix.count)
        let prefix = String(trimmed[..<prefixEndIndex])
        guard !prefix.isEmpty,
              !prefix.hasPrefix("."),
              !prefix.hasSuffix("."),
              prefix.unicodeScalars.allSatisfy({ schemeSafeCharacters.contains($0) }) else {
            return nil
        }
        return "com.googleusercontent.apps.\(prefix)"
    }

    static func redirectUri(for clientId: String) -> String? {
        guard let scheme = reversedClientIdScheme(for: clientId) else {
            return nil
        }
        return "\(scheme):/oauth2redirect/google"
    }

    static func buildAuthorizationUrl(
        clientId: String,
        redirectUri: String,
        codeChallenge: String,
        state: String,
        hashedNonce: String
    ) -> URL? {
        let cleanClientId = clientId.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanRedirect = redirectUri.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanChallenge = codeChallenge.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanState = state.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanNonce = hashedNonce.trimmingCharacters(in: .whitespacesAndNewlines)

        guard reversedClientIdScheme(for: cleanClientId) != nil,
              !cleanRedirect.isEmpty,
              !cleanChallenge.isEmpty,
              !cleanState.isEmpty,
              !cleanNonce.isEmpty,
              var components = URLComponents(string: authorizationEndpoint) else {
            return nil
        }
        components.queryItems = [
            URLQueryItem(name: "client_id", value: cleanClientId),
            URLQueryItem(name: "redirect_uri", value: cleanRedirect),
            URLQueryItem(name: "response_type", value: "code"),
            URLQueryItem(name: "scope", value: "openid email profile"),
            URLQueryItem(name: "code_challenge", value: cleanChallenge),
            URLQueryItem(name: "code_challenge_method", value: "S256"),
            URLQueryItem(name: "state", value: cleanState),
            URLQueryItem(name: "nonce", value: cleanNonce),
        ]
        return components.url
    }

    static func parseAuthorizationCallback(
        url: URL,
        expectedState: String
    ) -> Result<String, IosOAuthFlowError> {
        guard let items = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems else {
            return .failure(.missingAuthorizationCode)
        }
        func queryValue(_ name: String) -> String? {
            items.first(where: { $0.name == name })?.value
        }

        if let errorCode = queryValue("error")?.trimmingCharacters(in: .whitespacesAndNewlines),
           !errorCode.isEmpty {
            if errorCode == "access_denied" {
                return .failure(.cancelled)
            }
            return .failure(.providerError(code: errorCode))
        }

        let cleanExpectedState = expectedState.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanExpectedState.isEmpty,
              let returnedState = queryValue("state"),
              returnedState == cleanExpectedState else {
            return .failure(.invalidState)
        }

        guard let code = queryValue("code")?.trimmingCharacters(in: .whitespacesAndNewlines),
              !code.isEmpty else {
            return .failure(.missingAuthorizationCode)
        }
        return .success(code)
    }

    static func buildTokenExchangeRequest(
        clientId: String,
        redirectUri: String,
        code: String,
        codeVerifier: String
    ) -> URLRequest? {
        let cleanClientId = clientId.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanRedirect = redirectUri.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanCode = code.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanVerifier = codeVerifier.trimmingCharacters(in: .whitespacesAndNewlines)

        guard reversedClientIdScheme(for: cleanClientId) != nil,
              !cleanRedirect.isEmpty,
              !cleanCode.isEmpty,
              !cleanVerifier.isEmpty,
              let url = URL(string: tokenEndpoint) else {
            return nil
        }

        let pairs: [(String, String)] = [
            ("grant_type", "authorization_code"),
            ("client_id", cleanClientId),
            ("code", cleanCode),
            ("code_verifier", cleanVerifier),
            ("redirect_uri", cleanRedirect),
        ]
        let formBody = pairs
            .map { "\(percentEncodeFormValue($0.0))=\(percentEncodeFormValue($0.1))" }
            .joined(separator: "&")

        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.timeoutInterval = 20
        request.setValue("application/x-www-form-urlencoded; charset=utf-8", forHTTPHeaderField: "Content-Type")
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        request.httpBody = Data(formBody.utf8)
        return request
    }

    static func extractIdToken(from responseData: Data) -> String? {
        struct TokenResponsePayload: Decodable {
            let idToken: String?

            enum CodingKeys: String, CodingKey {
                case idToken = "id_token"
            }
        }
        guard let decoded = try? JSONDecoder().decode(TokenResponsePayload.self, from: responseData),
              let token = decoded.idToken?.trimmingCharacters(in: .whitespacesAndNewlines),
              !token.isEmpty else {
            return nil
        }
        return token
    }

    private static func percentEncodeFormValue(_ value: String) -> String {
        value.addingPercentEncoding(withAllowedCharacters: formUnreservedCharacters) ?? value
    }
}

struct IosStoredMomentsTokens: Codable, Equatable {
    let accessToken: String
    let refreshToken: String?
}

/// Hardware-backed iOS Keychain store (`ThisDeviceOnly`) for rotating Moments bearer & refresh tokens (ADR-0009).
final class IosKeychainTokenStore {
    static let defaultService = "com.wordway.app.moments.tokens"
    static let defaultAccount = "active_session"

    private let service: String
    private let account: String

    init(
        service: String = IosKeychainTokenStore.defaultService,
        account: String = IosKeychainTokenStore.defaultAccount
    ) {
        self.service = service
        self.account = account
    }

    static func encodePayload(accessToken: String, refreshToken: String?) -> Data? {
        let trimmedAccess = accessToken.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmedAccess.isEmpty else {
            return nil
        }
        let cleanRefresh = refreshToken?.trimmingCharacters(in: .whitespacesAndNewlines)
        let normalizedRefresh = (cleanRefresh?.isEmpty == false) ? cleanRefresh : nil
        let payload = IosStoredMomentsTokens(
            accessToken: trimmedAccess,
            refreshToken: normalizedRefresh
        )
        return try? JSONEncoder().encode(payload)
    }

    static func decodePayload(from data: Data) -> IosStoredMomentsTokens? {
        guard let decoded = try? JSONDecoder().decode(IosStoredMomentsTokens.self, from: data) else {
            return nil
        }
        let trimmedAccess = decoded.accessToken.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmedAccess.isEmpty else {
            return nil
        }
        let cleanRefresh = decoded.refreshToken?.trimmingCharacters(in: .whitespacesAndNewlines)
        let normalizedRefresh = (cleanRefresh?.isEmpty == false) ? cleanRefresh : nil
        return IosStoredMomentsTokens(
            accessToken: trimmedAccess,
            refreshToken: normalizedRefresh
        )
    }

    func read() -> IosStoredMomentsTokens? {
        var query = baseQuery()
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne

        var item: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &item)
        if status == errSecItemNotFound {
            return nil
        }
        guard status == errSecSuccess, let data = item as? Data else {
            if status != errSecInteractionNotAllowed {
                clear()
            }
            return nil
        }
        guard let decoded = Self.decodePayload(from: data) else {
            clear()
            return nil
        }
        return decoded
    }

    func write(accessToken: String, refreshToken: String?) {
        guard let encoded = Self.encodePayload(accessToken: accessToken, refreshToken: refreshToken) else {
            clear()
            return
        }
        let query = baseQuery()
        let updateAttributes: [String: Any] = [
            kSecValueData as String: encoded,
            kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
        ]
        let updateStatus = SecItemUpdate(query as CFDictionary, updateAttributes as CFDictionary)
        if updateStatus == errSecItemNotFound {
            addItem(encodedData: encoded)
        } else if updateStatus != errSecSuccess {
            clear()
            addItem(encodedData: encoded)
        }
    }

    func clear() {
        _ = SecItemDelete(baseQuery() as CFDictionary)
    }

    private func addItem(encodedData: Data) {
        var addQuery = baseQuery()
        addQuery[kSecValueData as String] = encodedData
        addQuery[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        _ = SecItemAdd(addQuery as CFDictionary, nil)
    }

    private func baseQuery() -> [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
        ]
    }
}

/// Fail-closed Release build gate for opt-in `WORDWAY_ENABLE_MOMENTS=true` (ADR-0009).
enum IosMomentsReleaseGate {
    private static let disallowedHosts: Set<String> = [
        "localhost",
        "127.0.0.1",
        "::1",
        "[::1]",
        "10.0.2.2",
        "0.0.0.0",
    ]

    static func isValidProductionMomentsUrl(_ raw: String?) -> Bool {
        guard let trimmed = raw?.trimmingCharacters(in: .whitespacesAndNewlines),
              !trimmed.isEmpty,
              !(trimmed.hasPrefix("$(") && trimmed.hasSuffix(")")),
              let components = URLComponents(string: trimmed),
              components.scheme?.lowercased() == "https",
              let host = components.host?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(),
              !host.isEmpty else {
            return false
        }
        if disallowedHosts.contains(host) || host.hasSuffix(".local") || host.hasSuffix(".localhost") {
            return false
        }
        return true
    }

    static func isValidGoogleIosClientId(_ raw: String?) -> Bool {
        guard let trimmed = raw?.trimmingCharacters(in: .whitespacesAndNewlines),
              !trimmed.isEmpty,
              !(trimmed.hasPrefix("$(") && trimmed.hasSuffix(")")) else {
            return false
        }
        return IosGoogleOAuthPkceHelper.reversedClientIdScheme(for: trimmed) != nil
    }

    static func isReleaseMomentsAllowed(
        requestedFlag: String?,
        momentsBaseUrl: String?,
        googleIosClientId: String?
    ) -> Bool {
        let normalizedFlag = requestedFlag?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard normalizedFlag == "true" else {
            return false
        }
        return isValidProductionMomentsUrl(momentsBaseUrl) && isValidGoogleIosClientId(googleIosClientId)
    }
}
