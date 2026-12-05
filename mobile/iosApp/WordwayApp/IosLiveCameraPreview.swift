import AVFoundation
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

/// Manages real iOS `AVCaptureSession` + `AVCapturePhotoOutput` capture with graceful fallback
/// to Bé Cam Studio on Simulator or denied camera permissions.
@MainActor
final class IosCameraController: NSObject, ObservableObject {
    @Published var availability: IosCameraAvailabilityState = .unavailable
    @Published var isCapturing: Bool = false

    let session = AVCaptureSession()
    private let photoOutput = AVCapturePhotoOutput()
    private let sessionQueue = DispatchQueue(label: "com.wordway.ios.camera.session")
    private var isConfigured: Bool = false
    private var pendingContinuation: CheckedContinuation<String?, Never>?
    private var pendingBatterySaver: Bool = false

    override init() {
        super.init()
        refreshAvailability()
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

    func requestPermission() {
        #if targetEnvironment(simulator)
        availability = .unavailable
        #else
        guard Self.preferredCameraDevice() != nil else {
            availability = .unavailable
            return
        }
        AVCaptureDevice.requestAccess(for: .video) { [weak self] granted in
            Task { @MainActor [weak self] in
                guard let self else { return }
                if granted {
                    self.availability = .liveReady
                    self.configureAndStartIfNeeded()
                } else {
                    self.availability = .permissionDenied
                }
            }
        }
        #endif
    }

    func startSession() {
        guard availability == .liveReady else { return }
        configureAndStartIfNeeded()
    }

    func stopSession() {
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
            let output = self.photoOutput
            let settings = AVCapturePhotoSettings()
            self.sessionQueue.async {
                output.capturePhoto(with: settings, delegate: self)
            }
        }
        #endif
    }

    private func configureAndStartIfNeeded() {
        #if !targetEnvironment(simulator)
        let captureSession = session
        let output = photoOutput
        let alreadyConfigured = isConfigured
        sessionQueue.async { [weak self] in
            if !alreadyConfigured {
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
            let continuation = self.pendingContinuation
            self.pendingContinuation = nil
            self.isCapturing = false

            guard let data = rawData, let image = UIImage(data: data) else {
                continuation?.resume(returning: nil)
                return
            }
            let compressedUrl = IosPhotoCompressor.compressAndStripExif(
                image: image,
                batterySaver: batterySaver
            )
            continuation?.resume(returning: compressedUrl?.absoluteString)
        }
    }
}

private final class CameraPreviewLayerHostView: UIView {
    override class var layerClass: AnyClass {
        AVCaptureVideoPreviewLayer.self
    }

    var previewLayer: AVCaptureVideoPreviewLayer {
        layer as! AVCaptureVideoPreviewLayer
    }
}

/// Edge-to-edge SwiftUI wrapper around `AVCaptureVideoPreviewLayer`.
struct IosLiveCameraPreview: UIViewRepresentable {
    @ObservedObject var controller: IosCameraController

    func makeUIView(context: Context) -> UIView {
        let host = CameraPreviewLayerHostView()
        host.backgroundColor = UIColor(red: 0.078, green: 0.067, blue: 0.059, alpha: 1.0)
        host.previewLayer.videoGravity = .resizeAspectFill
        host.previewLayer.session = controller.session
        return host
    }

    func updateUIView(_ uiView: UIView, context: Context) {
        guard let host = uiView as? CameraPreviewLayerHostView else { return }
        if host.previewLayer.session !== controller.session {
            host.previewLayer.session = controller.session
        }
    }
}
#endif
