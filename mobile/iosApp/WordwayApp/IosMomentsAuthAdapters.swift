#if canImport(AuthenticationServices)
import AuthenticationServices
#endif
import Foundation
#if canImport(UIKit)
import UIKit
#endif
import WordwayShared

/// Synchronous iOS Keychain bridge implementing KMP `IosSecureTokenStorageBridge` (ADR-0009).
final class IosKeychainSecureTokenBridge: NSObject, IosSecureTokenStorageBridge {
    private let store: IosKeychainTokenStore

    init(store: IosKeychainTokenStore = IosKeychainTokenStore()) {
        self.store = store
        super.init()
    }

    func readAccessToken() -> String? {
        store.read()?.accessToken
    }

    func readRefreshToken() -> String? {
        store.read()?.refreshToken
    }

    func writeTokens(accessToken: String, refreshToken: String?) {
        store.write(accessToken: accessToken, refreshToken: refreshToken)
    }

    func clearTokens() {
        store.clear()
    }
}

/// Outcome returned by native iOS Apple and Google authentication adapters.
enum IosNativeAuthResult: Equatable, Sendable {
    case success(idToken: String, rawNonce: String, displayName: String? = nil)
    case cancelled
    case unavailable(messageVi: String)
    case failed(messageVi: String)
}

#if canImport(AuthenticationServices) && canImport(UIKit)
@MainActor
private final class IosAuthPresentationContextProvider:
    NSObject,
    ASAuthorizationControllerPresentationContextProviding,
    ASWebAuthenticationPresentationContextProviding
{
    func presentationAnchor(for controller: ASAuthorizationController) -> ASPresentationAnchor {
        resolveAnchor()
    }

    func presentationAnchor(for session: ASWebAuthenticationSession) -> ASPresentationAnchor {
        resolveAnchor()
    }

    private func resolveAnchor() -> ASPresentationAnchor {
        let windowScenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        let activeScenes = windowScenes.filter { $0.activationState == .foregroundActive }
        if let keyWindow = activeScenes.flatMap(\.windows).first(where: \.isKeyWindow) {
            return keyWindow
        }
        if let firstWindow = windowScenes.flatMap(\.windows).first {
            return firstWindow
        }
        return ASPresentationAnchor()
    }
}

private final class IosAppleSignInCoordinator: NSObject, ASAuthorizationControllerDelegate {
    private let rawNonce: String
    private let lock = NSLock()
    private var continuation: CheckedContinuation<IosNativeAuthResult, Never>?

    init(
        rawNonce: String,
        continuation: CheckedContinuation<IosNativeAuthResult, Never>
    ) {
        self.rawNonce = rawNonce
        self.continuation = continuation
        super.init()
    }

    func authorizationController(
        controller: ASAuthorizationController,
        didCompleteWithAuthorization authorization: ASAuthorization
    ) {
        guard let credential = authorization.credential as? ASAuthorizationAppleIDCredential,
              let tokenData = credential.identityToken,
              let idToken = String(data: tokenData, encoding: .utf8)?
                  .trimmingCharacters(in: .whitespacesAndNewlines),
              !idToken.isEmpty else {
            finish(with: .failed(messageVi: "Apple không trả về mã xác thực hợp lệ. Vui lòng thử lại."))
            return
        }
        let formattedFullName: String? = credential.fullName.flatMap { components in
            let formatted = PersonNameComponentsFormatter.localizedString(from: components, style: .default)
                .trimmingCharacters(in: .whitespacesAndNewlines)
            return formatted.isEmpty ? nil : formatted
        }
        finish(with: .success(idToken: idToken, rawNonce: rawNonce, displayName: formattedFullName))
    }

    func authorizationController(
        controller: ASAuthorizationController,
        didCompleteWithError error: Error
    ) {
        if let authError = error as? ASAuthorizationError {
            switch authError.code {
            case .canceled:
                finish(with: .cancelled)
                return
            case .notHandled, .notInteractive:
                finish(with: .unavailable(messageVi: "Đăng nhập bằng Apple hiện không khả dụng trên thiết bị này."))
                return
            default:
                break
            }
        }
        finish(with: .failed(messageVi: "Không thể đăng nhập bằng Apple lúc này. Vui lòng thử lại."))
    }

    private func finish(with result: IosNativeAuthResult) {
        lock.lock()
        let activeContinuation = continuation
        continuation = nil
        lock.unlock()
        activeContinuation?.resume(returning: result)
    }
}
#endif

/// Native iOS Sign in with Apple adapter backed by `AuthenticationServices` and `CryptoKit` nonces.
@MainActor
final class IosAppleSignInAdapter {
    #if canImport(AuthenticationServices) && canImport(UIKit)
    private var activeCoordinator: IosAppleSignInCoordinator?
    private var activePresentationProvider: IosAuthPresentationContextProvider?
    #endif

    func signIn() async -> IosNativeAuthResult {
        #if canImport(AuthenticationServices) && canImport(UIKit)
        let rawNonce: String
        do {
            rawNonce = try IosOAuthNonceHelper.generateRawNonce()
        } catch {
            return .failed(messageVi: "Không thể khởi tạo phiên xác thực Apple an toàn. Vui lòng thử lại.")
        }

        let request = ASAuthorizationAppleIDProvider().createRequest()
        request.requestedScopes = [.fullName, .email]
        request.nonce = IosOAuthNonceHelper.sha256Hex(rawNonce)

        let controller = ASAuthorizationController(authorizationRequests: [request])
        let presentationProvider = IosAuthPresentationContextProvider()
        activePresentationProvider = presentationProvider
        defer {
            activeCoordinator = nil
            activePresentationProvider = nil
        }

        return await withCheckedContinuation { continuation in
            let coordinator = IosAppleSignInCoordinator(
                rawNonce: rawNonce,
                continuation: continuation
            )
            self.activeCoordinator = coordinator
            controller.delegate = coordinator
            controller.presentationContextProvider = presentationProvider
            controller.performRequests()
        }
        #else
        return .unavailable(messageVi: "Đăng nhập bằng Apple chỉ khả dụng trên thiết bị iOS.")
        #endif
    }
}

/// Native iOS Google Sign-In adapter using built-in `ASWebAuthenticationSession` + OAuth 2.0 S256 PKCE
/// with zero third-party Swift Package Manager dependencies (ADR-0009).
@MainActor
final class IosGoogleSignInAdapter {
    private let urlSession: URLSession
    #if canImport(AuthenticationServices) && canImport(UIKit)
    private var activeSession: ASWebAuthenticationSession?
    private var activePresentationProvider: IosAuthPresentationContextProvider?
    #endif

    init(urlSession: URLSession = .shared) {
        self.urlSession = urlSession
    }

    func signIn(clientId: String?) async -> IosNativeAuthResult {
        #if canImport(AuthenticationServices) && canImport(UIKit)
        guard let trimmedClientId = clientId?.trimmingCharacters(in: .whitespacesAndNewlines),
              !trimmedClientId.isEmpty,
              let callbackScheme = IosGoogleOAuthPkceHelper.reversedClientIdScheme(for: trimmedClientId),
              let redirectUri = IosGoogleOAuthPkceHelper.redirectUri(for: trimmedClientId) else {
            return .unavailable(
                messageVi: "Đăng nhập bằng Google chưa được cấu hình cho bản iOS này. Bạn có thể dùng Apple hoặc Email OTP."
            )
        }

        let pkce: IosPkcePair
        let state: String
        let rawNonce: String
        do {
            pkce = try IosOAuthNonceHelper.generatePkcePair()
            state = try IosOAuthNonceHelper.generateRawNonce(byteCount: 24)
            rawNonce = try IosOAuthNonceHelper.generateRawNonce(byteCount: 32)
        } catch {
            return .failed(messageVi: "Không thể khởi tạo phiên xác thực Google an toàn. Vui lòng thử lại.")
        }

        let hashedNonce = IosOAuthNonceHelper.sha256Hex(rawNonce)
        guard let authUrl = IosGoogleOAuthPkceHelper.buildAuthorizationUrl(
            clientId: trimmedClientId,
            redirectUri: redirectUri,
            codeChallenge: pkce.challenge,
            state: state,
            hashedNonce: hashedNonce
        ) else {
            return .unavailable(
                messageVi: "Cấu hình Google Sign-In chưa hợp lệ. Bạn có thể dùng Apple hoặc Email OTP."
            )
        }

        let callbackOutcome = await runWebAuthSession(
            authUrl: authUrl,
            callbackScheme: callbackScheme,
            expectedState: state
        )

        let authorizationCode: String
        switch callbackOutcome {
        case .success(let code):
            authorizationCode = code
        case .failure(.cancelled):
            return .cancelled
        case .failure(.invalidState):
            return .failed(messageVi: "Phiên đăng nhập Google không khớp trạng thái bảo mật. Vui lòng thử lại.")
        case .failure:
            return .failed(messageVi: "Không thể hoàn tất đăng nhập Google. Vui lòng thử lại.")
        }

        guard let tokenRequest = IosGoogleOAuthPkceHelper.buildTokenExchangeRequest(
            clientId: trimmedClientId,
            redirectUri: redirectUri,
            code: authorizationCode,
            codeVerifier: pkce.verifier
        ) else {
            return .failed(messageVi: "Không thể gửi yêu cầu xác thực tới Google. Vui lòng thử lại.")
        }

        let session = urlSession
        let exchangedIdToken: String? = await Task.detached(priority: .userInitiated) {
            do {
                let (data, response) = try await session.data(for: tokenRequest)
                guard let http = response as? HTTPURLResponse,
                      (200...299).contains(http.statusCode) else {
                    return nil
                }
                return IosGoogleOAuthPkceHelper.extractIdToken(from: data)
            } catch {
                return nil
            }
        }.value

        guard let idToken = exchangedIdToken, !idToken.isEmpty else {
            return .failed(messageVi: "Không thể hoàn tất xác thực với máy chủ Google. Vui lòng kiểm tra mạng và thử lại.")
        }
        return .success(idToken: idToken, rawNonce: rawNonce, displayName: nil)
        #else
        return .unavailable(messageVi: "Đăng nhập bằng Google chỉ khả dụng trên thiết bị iOS.")
        #endif
    }

    #if canImport(AuthenticationServices) && canImport(UIKit)
    private func runWebAuthSession(
        authUrl: URL,
        callbackScheme: String,
        expectedState: String
    ) async -> Result<String, IosOAuthFlowError> {
        let presentationProvider = IosAuthPresentationContextProvider()
        activePresentationProvider = presentationProvider
        defer {
            activeSession = nil
            activePresentationProvider = nil
        }

        return await withCheckedContinuation { continuation in
            let lock = NSLock()
            var finished = false
            func resumeOnce(_ result: Result<String, IosOAuthFlowError>) {
                lock.lock()
                let shouldResume = !finished
                finished = true
                lock.unlock()
                if shouldResume {
                    continuation.resume(returning: result)
                }
            }

            let session = ASWebAuthenticationSession(
                url: authUrl,
                callbackURLScheme: callbackScheme
            ) { callbackUrl, error in
                if let asError = error as? ASWebAuthenticationSessionError,
                   asError.code == .canceledLogin {
                    resumeOnce(.failure(.cancelled))
                    return
                }
                if error != nil {
                    resumeOnce(.failure(.providerError(code: "web_auth_failed")))
                    return
                }
                guard let callbackUrl else {
                    resumeOnce(.failure(.missingAuthorizationCode))
                    return
                }
                let parsed = IosGoogleOAuthPkceHelper.parseAuthorizationCallback(
                    url: callbackUrl,
                    expectedState: expectedState
                )
                resumeOnce(parsed)
            }
            session.presentationContextProvider = presentationProvider
            session.prefersEphemeralWebBrowserSession = false
            self.activeSession = session
            if !session.start() {
                resumeOnce(.failure(.providerError(code: "session_start_failed")))
            }
        }
    }
    #endif
}
