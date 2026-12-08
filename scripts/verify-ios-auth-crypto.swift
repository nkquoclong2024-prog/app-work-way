import Foundation

private func fail(_ message: String) -> Never {
    fputs("FAIL: \(message)\n", stderr)
    exit(1)
}

private func assertEqual<T: Equatable>(_ actual: T, _ expected: T, _ label: String) {
    if actual != expected {
        fail("\(label): expected \(expected), got \(actual)")
    }
}

private func assertTrue(_ condition: Bool, _ label: String) {
    if !condition {
        fail(label)
    }
}

private func assertFalse(_ condition: Bool, _ label: String) {
    if condition {
        fail(label)
    }
}

private func assertNil<T>(_ value: T?, _ label: String) {
    if let value {
        fail("\(label): expected nil, got \(value)")
    }
}

@main
enum VerifyIosAuthCrypto {
    static func main() {
        verifyPkceAndSha256Vectors()
        verifyGoogleClientIdAndPlaceholderRejection()
        verifyAuthorizationUrlAndCallbackParsing()
        verifyTokenExchangeAndPayloadCodec()
        verifyReleaseGateFailClosedMatrix()
        print("iOS Moments auth crypto & fail-closed release gate checks passed.")
    }

    private static func verifyPkceAndSha256Vectors() {
        // RFC 7636 Appendix B S256 test vector
        let rfcVerifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
        let rfcChallenge = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"
        assertEqual(
            IosOAuthNonceHelper.pkceS256Challenge(for: rfcVerifier),
            rfcChallenge,
            "RFC 7636 Appendix B PKCE S256 vector"
        )

        // NIST FIPS 180-4 SHA-256 test vectors
        assertEqual(
            IosOAuthNonceHelper.sha256Hex("abc"),
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            "NIST SHA-256('abc')"
        )
        assertEqual(
            IosOAuthNonceHelper.sha256Hex(""),
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            "NIST SHA-256('')"
        )

        do {
            let pair = try IosOAuthNonceHelper.generatePkcePair()
            assertEqual(pair.verifier.count, 43, "32-byte base64url PKCE verifier length")
            assertFalse(pair.verifier.contains("+") || pair.verifier.contains("/") || pair.verifier.contains("="), "PKCE verifier must be URL-safe base64url")
            assertEqual(
                IosOAuthNonceHelper.pkceS256Challenge(for: pair.verifier),
                pair.challenge,
                "Generated PKCE pair S256 consistency"
            )
            let rawNonce = try IosOAuthNonceHelper.generateRawNonce(byteCount: 32)
            assertEqual(rawNonce.count, 43, "32-byte base64url rawNonce length")
            assertEqual(IosOAuthNonceHelper.sha256Hex(rawNonce).count, 64, "SHA-256 hex digest length")
        } catch {
            fail("Unexpected entropy failure: \(error)")
        }

        do {
            _ = try IosOAuthNonceHelper.generateRawNonce(byteCount: 0)
            fail("generateRawNonce(byteCount: 0) must throw entropyUnavailable")
        } catch let err as IosOAuthFlowError {
            assertEqual(err, .entropyUnavailable, "zero-byte nonce error")
        } catch {
            fail("Unexpected error for zero-byte nonce: \(error)")
        }
    }

    private static func verifyGoogleClientIdAndPlaceholderRejection() {
        let validId = "1234567890-abcdef123456.apps.googleusercontent.com"
        assertEqual(
            IosGoogleOAuthPkceHelper.reversedClientIdScheme(for: validId),
            "com.googleusercontent.apps.1234567890-abcdef123456",
            "Valid reversed client ID scheme"
        )
        assertEqual(
            IosGoogleOAuthPkceHelper.redirectUri(for: validId),
            "com.googleusercontent.apps.1234567890-abcdef123456:/oauth2redirect/google",
            "Valid Google OAuth redirect URI"
        )

        let rejectedIds = [
            "",
            "   ",
            "$(WORDWAY_GOOGLE_IOS_CLIENT_ID)",
            "replace-with-ios-client.apps.googleusercontent.com",
            "dev-client.apps.googleusercontent.com",
            "my-placeholder-client.apps.googleusercontent.com",
            "PLACEHOLDER.apps.googleusercontent.com",
            "example-client.apps.googleusercontent.com",
            "ExampleApp.apps.googleusercontent.com",
            ".leadingdot.apps.googleusercontent.com",
            "trailingdot..apps.googleusercontent.com",
            "1234567890.evil.com",
            ".apps.googleusercontent.com",
        ]
        for rejected in rejectedIds {
            assertNil(
                IosGoogleOAuthPkceHelper.reversedClientIdScheme(for: rejected),
                "reversedClientIdScheme must reject '\(rejected)'"
            )
            assertFalse(
                IosMomentsReleaseGate.isValidGoogleIosClientId(rejected),
                "isValidGoogleIosClientId must reject '\(rejected)'"
            )
        }
    }

    private static func verifyAuthorizationUrlAndCallbackParsing() {
        let validId = "1234567890-abcdef123456.apps.googleusercontent.com"
        guard let redirect = IosGoogleOAuthPkceHelper.redirectUri(for: validId),
              let authUrl = IosGoogleOAuthPkceHelper.buildAuthorizationUrl(
                  clientId: validId,
                  redirectUri: redirect,
                  codeChallenge: "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
                  state: "csrf-state-xyz",
                  hashedNonce: IosOAuthNonceHelper.sha256Hex("raw-nonce-1")
              ) else {
            fail("Failed to build valid Google authorization URL")
        }
        let items = URLComponents(url: authUrl, resolvingAgainstBaseURL: false)?.queryItems ?? []
        let query = Dictionary(uniqueKeysWithValues: items.compactMap { item in
            item.value.map { (item.name, $0) }
        })
        assertEqual(query["client_id"], validId, "auth URL client_id")
        assertEqual(query["redirect_uri"], redirect, "auth URL redirect_uri")
        assertEqual(query["response_type"], "code", "auth URL response_type")
        assertEqual(query["code_challenge_method"], "S256", "auth URL code_challenge_method")
        assertEqual(query["state"], "csrf-state-xyz", "auth URL state")
        assertEqual(query["nonce"], IosOAuthNonceHelper.sha256Hex("raw-nonce-1"), "auth URL hashed nonce")

        let goodCallback = URL(string: "\(redirect)?state=csrf-state-xyz&code=auth-code-123")!
        assertEqual(
            IosGoogleOAuthPkceHelper.parseAuthorizationCallback(url: goodCallback, expectedState: "csrf-state-xyz"),
            .success("auth-code-123"),
            "Valid OAuth callback"
        )

        let wrongStateCallback = URL(string: "\(redirect)?state=evil-state&code=auth-code-123")!
        assertEqual(
            IosGoogleOAuthPkceHelper.parseAuthorizationCallback(url: wrongStateCallback, expectedState: "csrf-state-xyz"),
            .failure(.invalidState),
            "CSRF state mismatch rejection"
        )

        let missingStateCallback = URL(string: "\(redirect)?code=auth-code-123")!
        assertEqual(
            IosGoogleOAuthPkceHelper.parseAuthorizationCallback(url: missingStateCallback, expectedState: "csrf-state-xyz"),
            .failure(.invalidState),
            "Missing CSRF state rejection"
        )

        let deniedCallback = URL(string: "\(redirect)?error=access_denied&state=csrf-state-xyz")!
        assertEqual(
            IosGoogleOAuthPkceHelper.parseAuthorizationCallback(url: deniedCallback, expectedState: "csrf-state-xyz"),
            .failure(.cancelled),
            "access_denied maps to .cancelled"
        )

        let providerErrCallback = URL(string: "\(redirect)?error=temporarily_unavailable")!
        assertEqual(
            IosGoogleOAuthPkceHelper.parseAuthorizationCallback(url: providerErrCallback, expectedState: "csrf-state-xyz"),
            .failure(.providerError(code: "temporarily_unavailable")),
            "provider error mapping"
        )

        let missingCodeCallback = URL(string: "\(redirect)?state=csrf-state-xyz")!
        assertEqual(
            IosGoogleOAuthPkceHelper.parseAuthorizationCallback(url: missingCodeCallback, expectedState: "csrf-state-xyz"),
            .failure(.missingAuthorizationCode),
            "Missing code rejection"
        )
    }

    private static func verifyTokenExchangeAndPayloadCodec() {
        let validId = "1234567890-abcdef123456.apps.googleusercontent.com"
        let redirect = IosGoogleOAuthPkceHelper.redirectUri(for: validId)!
        guard let request = IosGoogleOAuthPkceHelper.buildTokenExchangeRequest(
            clientId: validId,
            redirectUri: redirect,
            code: "code-abc",
            codeVerifier: "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
        ),
            let bodyData = request.httpBody,
            let bodyStr = String(data: bodyData, encoding: .utf8) else {
            fail("Failed to build token exchange request")
        }
        assertEqual(request.httpMethod, "POST", "Token exchange HTTP method")
        assertTrue(bodyStr.contains("grant_type=authorization_code"), "Form body grant_type")
        assertTrue(bodyStr.contains("code_verifier=dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"), "Form body code_verifier")
        assertTrue(bodyStr.contains("code=code-abc"), "Form body code")

        assertEqual(
            IosGoogleOAuthPkceHelper.extractIdToken(from: Data(#"{"id_token":"jwt.header.sig"}"#.utf8)),
            "jwt.header.sig",
            "extractIdToken valid JSON"
        )
        assertNil(
            IosGoogleOAuthPkceHelper.extractIdToken(from: Data(#"{"id_token":"   "}"#.utf8)),
            "extractIdToken rejects blank id_token"
        )

        guard let encoded = IosKeychainTokenStore.encodePayload(accessToken: "ww_acc_1", refreshToken: "ww_ref_1"),
              let decoded = IosKeychainTokenStore.decodePayload(from: encoded) else {
            fail("Keychain payload round-trip failed")
        }
        assertEqual(decoded, IosStoredMomentsTokens(accessToken: "ww_acc_1", refreshToken: "ww_ref_1"), "Keychain token round-trip")
        assertNil(IosKeychainTokenStore.encodePayload(accessToken: "   ", refreshToken: "ww_ref_1"), "Blank accessToken rejected")
    }

    private static func verifyReleaseGateFailClosedMatrix() {
        let prodUrl = "https://moments.wordway.app/api/moments/v1"
        let prodClientId = "9876543210-prodiosapp.apps.googleusercontent.com"

        assertTrue(
            IosMomentsReleaseGate.isReleaseMomentsAllowed(
                requestedFlag: "true",
                momentsBaseUrl: prodUrl,
                googleIosClientId: prodClientId
            ),
            "Valid release config must be allowed"
        )
        assertTrue(
            IosMomentsReleaseGate.isReleaseMomentsAllowed(
                requestedFlag: " TRUE ",
                momentsBaseUrl: prodUrl,
                googleIosClientId: prodClientId
            ),
            "Case-insensitive trimmed 'true' must be allowed"
        )

        for flag in [nil, "", "false", "FALSE", "1", "yes", "$(WORDWAY_ENABLE_MOMENTS)"] {
            assertFalse(
                IosMomentsReleaseGate.isReleaseMomentsAllowed(
                    requestedFlag: flag,
                    momentsBaseUrl: prodUrl,
                    googleIosClientId: prodClientId
                ),
                "Release gate must fail closed for flag=\(String(describing: flag))"
            )
        }

        for badUrl in [
            nil,
            "",
            "$(WORDWAY_MOMENTS_BASE_URL)",
            "http://moments.wordway.app/api/moments/v1",
            "https://localhost/api/moments/v1",
            "https://127.0.0.1:8082/api/moments/v1",
            "https://10.0.2.2:8082/api/moments/v1",
            "https://0.0.0.0/api/moments/v1",
            "https://dev.local/api/moments/v1",
            "https://api.localhost/api/moments/v1",
        ] {
            assertFalse(
                IosMomentsReleaseGate.isReleaseMomentsAllowed(
                    requestedFlag: "true",
                    momentsBaseUrl: badUrl,
                    googleIosClientId: prodClientId
                ),
                "Release gate must fail closed for url=\(String(describing: badUrl))"
            )
        }

        for badClient in [
            nil,
            "",
            "$(WORDWAY_GOOGLE_IOS_CLIENT_ID)",
            "replace-with-ios.apps.googleusercontent.com",
            "dev-ios.apps.googleusercontent.com",
            "placeholder-ios.apps.googleusercontent.com",
            "example-ios.apps.googleusercontent.com",
            "not-google.example.org",
        ] {
            assertFalse(
                IosMomentsReleaseGate.isReleaseMomentsAllowed(
                    requestedFlag: "true",
                    momentsBaseUrl: prodUrl,
                    googleIosClientId: badClient
                ),
                "Release gate must fail closed for clientId=\(String(describing: badClient))"
            )
        }
    }
}
