import AVFoundation
import Observation
import SwiftUI
#if canImport(UIKit)
import UIKit
#endif

enum IosCameraAvailabilityState: Equatable {
    case liveReady
    case permissionRequired
    case permissionDenied
    case unavailable
}

/// Queue-confined configuration flag serialized strictly on `sessionQueue`.
private final class SessionConfigState {
    var configured: Bool = false
}

/// Manages real iOS `AVCaptureSession` + `AVCapturePhotoOutput` capture with graceful fallback
/// to Bé Cam Studio on Simulator or denied camera permissions.
@MainActor
@Observable
final class IosCameraController: NSObject {
    var availability: IosCameraAvailabilityState = .unavailable
    var isCapturing: Bool = false

    @ObservationIgnored let session = AVCaptureSession()
    @ObservationIgnored private let photoOutput = AVCapturePhotoOutput()
    @ObservationIgnored private let sessionQueue = DispatchQueue(label: "com.wordway.ios.camera.session")
    @ObservationIgnored private let configState = SessionConfigState()
    @ObservationIgnored private var isConfigured: Bool = false
    @ObservationIgnored private var pendingContinuation: CheckedContinuation<String?, Never>?
    @ObservationIgnored private var pendingBatterySaver: Bool = false
    @ObservationIgnored private var captureTimeoutTask: Task<Void, Never>?
    @ObservationIgnored private var notificationTokens: [NSObjectProtocol] = []

    override init() {
        super.init()
        observeSessionInterruptions()
        refreshAvailability()
    }

    deinit {
        for token in notificationTokens {
            NotificationCenter.default.removeObserver(token)
        }
        captureTimeoutTask?.cancel()
        stopSessionImmediate()
    }

    func refreshAvailability() {
        #if targetEnvironment(simulator)
        availability = .unavailable
        #else
        guard Self.preferredCameraDevice() != nil else {
            availability = .unavailable
            return
        }
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .authorized:
            availability = .liveReady
            configureAndStartIfNeeded()
        case .notDetermined:
            availability = .permissionRequired
        case .denied, .restricted:
            availability = .permissionDenied
        @unknown default:
            availability = .unavailable
        }
        #endif
    }

    func requestPermission(completion: @escaping (Bool) -> Void = { _ in }) {
        #if targetEnvironment(simulator)
        availability = .unavailable
        completion(false)
        #else
        guard Self.preferredCameraDevice() != nil else {
            availability = .unavailable
            completion(false)
            return
        }
        AVCaptureDevice.requestAccess(for: .video) { [weak self] granted in
            Task { @MainActor [weak self] in
                guard let self else {
                    completion(granted)
                    return
                }
                if granted {
                    self.availability = .liveReady
                    self.configureAndStartIfNeeded()
                } else {
                    self.availability = .permissionDenied
                }
                completion(granted)
            }
        }
        #endif
    }

    func startSession() {
        guard availability == .liveReady else { return }
        configureAndStartIfNeeded()
    }

    func stopSession() {
        resumePendingCapture(nil)
        stopSessionImmediate()
    }

    nonisolated func stopSessionImmediate() {
        let captureSession = session
        sessionQueue.async {
            if captureSession.isRunning {
                captureSession.stopRunning()
            }
        }
    }

    func capturePhoto(batterySaver: Bool = false) async -> String? {
        #if targetEnvironment(simulator) || !canImport(UIKit)
        return nil
        #else
        guard availability == .liveReady, isConfigured, !isCapturing else {
            return nil
        }
        isCapturing = true
        pendingBatterySaver = batterySaver
        return await withCheckedContinuation { continuation in
            self.pendingContinuation = continuation
            self.captureTimeoutTask?.cancel()
            self.captureTimeoutTask = Task { [weak self] in
                try? await Task.sleep(for: .seconds(6))
                guard !Task.isCancelled else { return }
                self?.resumePendingCapture(nil)
            }
            let captureSession = self.session
            let output = self.photoOutput
            let settings = AVCapturePhotoSettings()
            self.sessionQueue.async { [weak self] in
                guard captureSession.isRunning,
                      output.connection(with: .video)?.isActive == true else {
                    Task { @MainActor [weak self] in
                        self?.resumePendingCapture(nil)
                    }
                    return
                }
                guard let self else { return }
                output.capturePhoto(with: settings, delegate: self)
            }
        }
        #endif
    }

    private func observeSessionInterruptions() {
        #if os(iOS)
        let center = NotificationCenter.default
        let interruptedToken = center.addObserver(
            forName: .AVCaptureSessionWasInterrupted,
            object: session,
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor [weak self] in
                self?.resumePendingCapture(nil)
            }
        }
        let errorToken = center.addObserver(
            forName: .AVCaptureSessionRuntimeError,
            object: session,
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor [weak self] in
                self?.resumePendingCapture(nil)
            }
        }
        notificationTokens = [interruptedToken, errorToken]
        #endif
    }

    fileprivate func resumePendingCapture(_ uri: String?) {
        captureTimeoutTask?.cancel()
        captureTimeoutTask = nil
        isCapturing = false
        let continuation = pendingContinuation
        pendingContinuation = nil
        continuation?.resume(returning: uri)
    }

    private func configureAndStartIfNeeded() {
        #if !targetEnvironment(simulator)
        let captureSession = session
        let output = photoOutput
        let stateBox = configState
        sessionQueue.async { [weak self] in
            if !stateBox.configured {
                captureSession.beginConfiguration()
                captureSession.sessionPreset = .photo
                do {
                    guard let device = Self.preferredCameraDevice() else {
                        captureSession.commitConfiguration()
                        Task { @MainActor [weak self] in
                            self?.availability = .unavailable
                        }
                        return
                    }
                    let input = try AVCaptureDeviceInput(device: device)
                    if captureSession.canAddInput(input) {
                        captureSession.addInput(input)
                    }
                    if captureSession.canAddOutput(output) {
                        captureSession.addOutput(output)
                    }
                    captureSession.commitConfiguration()
                    stateBox.configured = true
                    Task { @MainActor [weak self] in
                        self?.isConfigured = true
                    }
                } catch {
                    captureSession.commitConfiguration()
                    Task { @MainActor [weak self] in
                        self?.availability = .unavailable
                    }
                    return
                }
            }
            if !captureSession.isRunning {
                captureSession.startRunning()
            }
        }
        #endif
    }

    nonisolated private static func preferredCameraDevice() -> AVCaptureDevice? {
        AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .back)
            ?? AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .front)
            ?? AVCaptureDevice.default(for: .video)
    }
}

#if canImport(UIKit)
extension IosCameraController: AVCapturePhotoCaptureDelegate {
    nonisolated func photoOutput(
        _ output: AVCapturePhotoOutput,
        didFinishProcessingPhoto photo: AVCapturePhoto,
        error: Error?
    ) {
        let rawData = (error == nil) ? photo.fileDataRepresentation() : nil
        Task { @MainActor [weak self] in
            guard let self else { return }
            let batterySaver = self.pendingBatterySaver
            guard let data = rawData else {
                self.resumePendingCapture(nil)
                return
            }
            let captured: (uri: String, image: UIImage)? = await Task.detached(priority: .userInitiated) {
                guard let image = UIImage(data: data),
                      let savedUrl = IosPhotoCompressor.compressAndStripExif(
                          image: image,
                          batterySaver: batterySaver
                      ) else {
                    return nil
                }
                return (uri: savedUrl.absoluteString, image: image)
            }.value
            if let captured, IosAsyncImageCache.shared.cachedImage(uriString: captured.uri) == nil {
                IosAsyncImageCache.shared.store(image: captured.image, uriString: captured.uri)
            }
            self.resumePendingCapture(captured?.uri)
        }
    }
}

private final class CameraPreviewLayerHostView: UIView {
    override class var layerClass: AnyClass {
        AVCaptureVideoPreviewLayer.self
    }

    var previewLayer: AVCaptureVideoPreviewLayer? {
        layer as? AVCaptureVideoPreviewLayer
    }
}

/// Edge-to-edge SwiftUI wrapper around `AVCaptureVideoPreviewLayer`.
struct IosLiveCameraPreview: UIViewRepresentable {
    var controller: IosCameraController

    func makeUIView(context: Context) -> UIView {
        let host = CameraPreviewLayerHostView()
        host.backgroundColor = UIColor(red: 0.078, green: 0.067, blue: 0.059, alpha: 1.0)
        host.previewLayer?.videoGravity = .resizeAspectFill
        host.previewLayer?.session = controller.session
        return host
    }

    func updateUIView(_ uiView: UIView, context: Context) {
        guard let host = uiView as? CameraPreviewLayerHostView else { return }
        if host.previewLayer?.session !== controller.session {
            host.previewLayer?.session = controller.session
        }
    }
}
#endif
