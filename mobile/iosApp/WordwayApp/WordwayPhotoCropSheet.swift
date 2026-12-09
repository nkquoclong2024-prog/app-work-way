import SwiftUI
#if canImport(UIKit)
import UIKit
#endif

/// Bespoke Tactile Crisp horizontal zoom track replacing stock SwiftUI `Slider` (`wordway-ui-kit.md`).
private struct WordwayZoomControl: View {
    @Binding var value: CGFloat
    let range: ClosedRange<CGFloat>
    var step: CGFloat = 0.25

    private var normalizedFraction: CGFloat {
        let span = max(0.001, range.upperBound - range.lowerBound)
        return min(1, max(0, (value - range.lowerBound) / span))
    }

    var body: some View {
        GeometryReader { geo in
            let thumbSize: CGFloat = 28
            let usableWidth = max(1, geo.size.width - thumbSize)
            let fillWidth = max(thumbSize * 0.5, usableWidth * normalizedFraction + thumbSize * 0.5)
            let thumbOffset = usableWidth * normalizedFraction

            ZStack(alignment: .leading) {
                Capsule()
                    .fill(Color.white.opacity(0.18))
                    .frame(height: 12)
                    .overlay(Capsule().stroke(WordwayColors.cameraGlassStroke, lineWidth: 1.5))

                ZStack(alignment: .top) {
                    Capsule().fill(WordwayColors.brandTangerine)
                    Capsule()
                        .fill(Color.white.opacity(0.35))
                        .frame(height: 3)
                        .padding(.horizontal, 6)
                        .padding(.top, 2.5)
                }
                .frame(width: fillWidth, height: 12)

                ZStack {
                    Circle()
                        .fill(WordwayColors.brandTangerineLip)
                        .frame(width: thumbSize, height: thumbSize)
                        .offset(y: 2)
                    Circle()
                        .fill(WordwayColors.surfaceElevated)
                        .frame(width: thumbSize, height: thumbSize)
                        .overlay(Circle().stroke(WordwayColors.brandTangerine, lineWidth: 2.5))
                }
                .offset(x: thumbOffset)
            }
            .frame(maxWidth: .infinity, minHeight: 44)
            .contentShape(Rectangle())
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { drag in
                        let clampedX = min(usableWidth, max(0, drag.location.x - thumbSize * 0.5))
                        let ratio = clampedX / usableWidth
                        value = range.lowerBound + ratio * (range.upperBound - range.lowerBound)
                    }
            )
        }
        .frame(height: 44)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Thu phóng ảnh")
        .accessibilityValue(String(format: "%.1fx", value))
        .accessibilityAdjustableAction { direction in
            switch direction {
            case .increment:
                value = min(range.upperBound, value + step)
            case .decrement:
                value = max(range.lowerBound, value - step)
            @unknown default:
                break
            }
        }
    }
}

/// Interactive circular-spotlight 1:1 crop & ObjectSticker cutout sheet for Ask & Card Detail (`ADR-0013`).
struct WordwayPhotoCropSheet: View {
    let sourcePhotoUri: String
    var batterySaver: Bool = false
    var onApplyCroppedUri: (String) -> Void
    var onApplyStickerUri: ((String) -> Void)? = nil
    var onDismiss: () -> Void

    @State private var zoom: CGFloat = 1.45
    @State private var lastZoom: CGFloat = 1.45
    @State private var panOffset: CGSize = .zero
    @State private var lastPanOffset: CGSize = .zero
    @State private var isSavingCrop: Bool = false
    @State private var isSegmentingSticker: Bool = false
    @State private var cropError: String? = nil
    #if canImport(UIKit)
    @State private var loadedImage: UIImage? = nil
    #endif

    private var isBusy: Bool {
        isSavingCrop || isSegmentingSticker
    }

    var body: some View {
        ZStack {
            WordwayColors.cameraDark.opacity(0.86)
                .ignoresSafeArea()
                .onTapGesture {
                    if !isBusy {
                        onDismiss()
                    }
                }

            VStack(spacing: 16) {
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(onApplyStickerUri != nil ? "Chỉnh nhãn dán vật thể" : "Căn chỉnh ảnh vật thể")
                            .font(WordwayFonts.titleLarge)
                            .foregroundColor(WordwayColors.inkOnDark)
                        Text(
                            onApplyStickerUri != nil
                                ? "Đưa vật vào vòng tròn để tách nhãn dán hoặc cắt ảnh"
                                : "Kéo & chụm để đưa vật vào vòng tròn"
                        )
                            .font(WordwayFonts.bodySmall)
                            .foregroundColor(WordwayColors.inkOnDark.opacity(0.75))
                    }
                    Spacer()
                    Button {
                        if !isBusy {
                            onDismiss()
                        }
                    } label: {
                        WordwayIcon(glyph: .close, tint: WordwayColors.inkOnDark, size: 16)
                            .frame(width: 44, height: 44)
                            .background(WordwayColors.cameraGlass)
                            .clipShape(Circle())
                            .overlay(Circle().stroke(WordwayColors.cameraGlassStroke, lineWidth: 1))
                    }
                    .buttonStyle(.plain)
                    .disabled(isBusy)
                    .accessibilityLabel("Đóng")
                }

                cropViewport()

                HStack(spacing: 12) {
                    Text("Thu phóng")
                        .font(WordwayFonts.labelChip)
                        .foregroundColor(WordwayColors.inkOnDark.opacity(0.85))
                    WordwayZoomControl(
                        // Keep the pinch baseline in sync so a pinch after using the track does not jump back.
                        value: Binding(
                            get: { zoom },
                            set: { newZoom in
                                zoom = newZoom
                                lastZoom = newZoom
                            }
                        ),
                        range: 1.0...3.5
                    )
                    Text(String(format: "%.1fx", zoom))
                        .font(WordwayFonts.labelChip)
                        .monospacedDigit()
                        .foregroundColor(WordwayColors.brandTangerine)
                        .frame(width: 40, alignment: .trailing)
                }

                if let err = cropError {
                    WordwayNoticeBanner(text: err, isError: true)
                }

                VStack(spacing: 10) {
                    if onApplyStickerUri != nil {
                        WordwayPrimaryButton(
                            text: isSegmentingSticker ? "Đang tách nhãn dán..." : "Tách nhãn dán vật thể",
                            icon: .sparkle,
                            tone: .burntOrange,
                            compact: true,
                            enabled: !isBusy
                        ) {
                            applyStickerCutout()
                        }
                    }

                    HStack(spacing: 12) {
                        WordwaySecondaryButton(text: "Đặt lại", compact: true, enabled: !isBusy) {
                            withAnimation(.spring(response: 0.28, dampingFraction: 0.8)) {
                                zoom = 1.45
                                lastZoom = 1.45
                                panOffset = .zero
                                lastPanOffset = .zero
                                cropError = nil
                            }
                        }

                        WordwayPrimaryButton(
                            text: isSavingCrop ? "Đang cắt ảnh..." : "Cắt ảnh tròn",
                            icon: .check,
                            tone: .success,
                            compact: true,
                            enabled: !isBusy
                        ) {
                            applyCrop()
                        }
                    }
                }
            }
            .padding(20)
            .background(Color(hex: 0x1E1A16))
            .clipShape(RoundedRectangle(cornerRadius: 28, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 28, style: .continuous)
                    .stroke(WordwayColors.cameraGlassStroke, lineWidth: 1.5)
            )
            .padding(.horizontal, 18)
        }
        #if canImport(UIKit)
        .task(id: sourcePhotoUri) {
            if let cached = IosAsyncImageCache.shared.cachedImage(uriString: sourcePhotoUri) {
                loadedImage = cached
                return
            }
            loadedImage = await IosAsyncImageCache.shared.loadImage(uriString: sourcePhotoUri)
        }
        #endif
        .onChange(of: zoom) { _, nextZoom in
            let clamped = clampedPanOffset(panOffset, for: nextZoom)
            panOffset = clamped
            lastPanOffset = clamped
        }
    }

    private static let viewportBoxSize: CGFloat = 264

    /// Computes rendered dimensions of `.scaledToFill()` inside the square `264×264` viewport
    /// accounting for portrait/landscape aspect ratios so pan and crop stay 1:1 aligned (`ADR-0015`).
    private func viewportScaledSize(for currentZoom: CGFloat) -> CGSize {
        let box = Self.viewportBoxSize
        let safeZoom = max(1.0, currentZoom)
        #if canImport(UIKit)
        if let image = loadedImage, image.size.width > 0, image.size.height > 0 {
            let shortSide = min(image.size.width, image.size.height)
            let fittedW = box * (image.size.width / shortSide)
            let fittedH = box * (image.size.height / shortSide)
            return CGSize(width: fittedW * safeZoom, height: fittedH * safeZoom)
        }
        #endif
        return CGSize(width: box * safeZoom, height: box * safeZoom)
    }

    private func clampedPanOffset(_ proposed: CGSize, for currentZoom: CGFloat) -> CGSize {
        let box = Self.viewportBoxSize
        let scaled = viewportScaledSize(for: currentZoom)
        let maxPanX = max(0, (scaled.width - box) * 0.5)
        let maxPanY = max(0, (scaled.height - box) * 0.5)
        return CGSize(
            width: max(-maxPanX, min(maxPanX, proposed.width)),
            height: max(-maxPanY, min(maxPanY, proposed.height))
        )
    }

    @ViewBuilder
    private func cropViewport() -> some View {
        let boxSize: CGFloat = Self.viewportBoxSize
        ZStack {
            #if canImport(UIKit)
            if let image = loadedImage {
                Image(uiImage: image)
                    .resizable()
                    .scaledToFill()
                    .frame(width: boxSize, height: boxSize)
                    .scaleEffect(zoom)
                    .offset(panOffset)
                    .clipped()
                    .gesture(
                        DragGesture()
                            .onChanged { value in
                                let proposed = CGSize(
                                    width: lastPanOffset.width + value.translation.width,
                                    height: lastPanOffset.height + value.translation.height
                                )
                                panOffset = clampedPanOffset(proposed, for: zoom)
                            }
                            .onEnded { _ in
                                lastPanOffset = panOffset
                            }
                    )
                    .simultaneousGesture(
                        MagnificationGesture()
                            .onChanged { scale in
                                zoom = max(1.0, min(3.5, lastZoom * scale))
                            }
                            .onEnded { _ in
                                lastZoom = zoom
                            }
                    )
            } else {
                WordwayPhotoVisual(photoUri: sourcePhotoUri, label: "Ảnh vật thể", height: boxSize, cornerRadius: 20)
            }
            #else
            WordwayPhotoVisual(photoUri: sourcePhotoUri, label: "Ảnh vật thể", height: boxSize, cornerRadius: 20)
            #endif

            // Circular spotlight frame overlay
            Circle()
                .stroke(WordwayColors.brandTangerine, lineWidth: 3)
                .frame(width: boxSize - 16, height: boxSize - 16)
                .allowsHitTesting(false)
        }
        .frame(width: boxSize, height: boxSize)
        .clipShape(RoundedRectangle(cornerRadius: 22, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 22, style: .continuous)
                .stroke(Color.white.opacity(0.28), lineWidth: 1.5)
        )
    }

    private func normalizedFocusCenter() -> (x: CGFloat, y: CGFloat) {
        let scaled = viewportScaledSize(for: zoom)
        let centerX = max(0.05, min(0.95, 0.5 - (panOffset.width / max(1, scaled.width))))
        let centerY = max(0.05, min(0.95, 0.5 - (panOffset.height / max(1, scaled.height))))
        return (x: centerX, y: centerY)
    }

    private func resolveLocalFileUrl(from raw: String) -> URL? {
        if let url = URL(string: raw), url.isFileURL {
            return url
        }
        if FileManager.default.fileExists(atPath: raw) {
            return URL(fileURLWithPath: raw)
        }
        return nil
    }

    private func applyStickerCutout() {
        guard let onApplyStickerUri else { return }
        guard !sourcePhotoUri.lowercased().hasPrefix("demo://") else {
            cropError = "Ảnh minh họa không hỗ trợ tách nhãn dán. Hãy chọn hoặc chụp ảnh thật."
            return
        }
        guard !IosMagicTouchStickerProcessor.isStickerPhotoUri(sourcePhotoUri) else {
            cropError = "Ảnh này đã là nhãn dán vật thể rồi."
            return
        }
        let focus = normalizedFocusCenter()
        let currentZoom = zoom
        let source = sourcePhotoUri
        let saver = batterySaver
        isSegmentingSticker = true
        cropError = nil
        Task {
            var tempSpotlightUrl: URL? = nil
            defer {
                if let tempUrl = tempSpotlightUrl {
                    try? FileManager.default.removeItem(at: tempUrl)
                }
            }

            var targetUri = source
            var tapX = focus.x
            var tapY = focus.y

            #if canImport(UIKit)
            if currentZoom > 1.15, let sourceUrl = resolveLocalFileUrl(from: source) {
                let spotlight = await Task.detached(priority: .userInitiated) {
                    IosPhotoCompressor.cropSpotlightForSticker(
                        sourceUrl: sourceUrl,
                        centerX: focus.x,
                        centerY: focus.y,
                        zoom: currentZoom,
                        contextMargin: 0.25
                    )
                }.value
                if let spotlight {
                    tempSpotlightUrl = spotlight.url
                    targetUri = spotlight.url.absoluteString
                    tapX = spotlight.tapNormalizedX
                    tapY = spotlight.tapNormalizedY
                }
            }
            #endif

            let stickerUri = await IosMagicTouchStickerProcessor.segmentToSticker(
                sourceUriString: targetUri,
                tapNormalizedX: tapX,
                tapNormalizedY: tapY,
                batterySaver: saver
            )
            await MainActor.run {
                defer { isSegmentingSticker = false }
                if let stickerUri, !stickerUri.isEmpty {
                    onApplyStickerUri(stickerUri)
                } else {
                    cropError = "Chưa tách được viền vật thể rõ ràng. Bạn có thể bấm Cắt ảnh tròn bên dưới."
                }
            }
        }
    }

    private func applyCrop() {
        #if canImport(UIKit)
        guard !sourcePhotoUri.hasPrefix("demo://") else {
            onApplyCroppedUri(sourcePhotoUri)
            return
        }
        guard let url = resolveLocalFileUrl(from: sourcePhotoUri) else {
            cropError = "Không tìm thấy ảnh gốc để cắt."
            return
        }
        isSavingCrop = true
        cropError = nil
        let focus = normalizedFocusCenter()
        let currentZoom = zoom
        let saver = batterySaver
        Task {
            let croppedUrl = await Task.detached(priority: .userInitiated) {
                IosPhotoCompressor.cropSquareObjectPhoto(
                    sourceUrl: url,
                    centerX: focus.x,
                    centerY: focus.y,
                    zoom: currentZoom,
                    batterySaver: saver
                )
            }.value
            await MainActor.run {
                defer { isSavingCrop = false }
                if let croppedUrl {
                    onApplyCroppedUri(croppedUrl.absoluteString)
                } else {
                    cropError = "Không thể cắt ảnh này. Hãy thử chỉnh lại vùng chọn hoặc đóng hộp thoại."
                }
            }
        }
        #else
        onApplyCroppedUri(sourcePhotoUri)
        #endif
    }
}
