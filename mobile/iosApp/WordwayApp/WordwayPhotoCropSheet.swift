import SwiftUI
#if canImport(UIKit)
import UIKit
#endif

/// Interactive circular-spotlight 1:1 crop sheet for adjusting a Card's cropped object Photo.
struct WordwayPhotoCropSheet: View {
    let sourcePhotoUri: String
    let batterySaver: Bool
    var onApplyCroppedUri: (String) -> Void
    var onDismiss: () -> Void

    @State private var zoom: CGFloat = 1.45
    @State private var lastZoom: CGFloat = 1.45
    @State private var panOffset: CGSize = .zero
    @State private var lastPanOffset: CGSize = .zero
    @State private var isSaving: Bool = false
    @State private var cropError: String? = nil

    #if canImport(UIKit)
    private var loadedImage: UIImage? {
        guard !sourcePhotoUri.hasPrefix("demo://") else { return nil }
        if let url = URL(string: sourcePhotoUri), url.isFileURL {
            return UIImage(contentsOfFile: url.path)
        }
        if FileManager.default.fileExists(atPath: sourcePhotoUri) {
            return UIImage(contentsOfFile: sourcePhotoUri)
        }
        return nil
    }
    #endif

    var body: some View {
        ZStack {
            WordwayColors.cameraDark.opacity(0.86)
                .ignoresSafeArea()
                .onTapGesture(perform: onDismiss)

            VStack(spacing: 16) {
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Căn chỉnh ảnh vật thể")
                            .font(WordwayFonts.titleLarge)
                            .foregroundColor(WordwayColors.inkOnDark)
                        Text("Kéo & chụm để đưa vật thể vào giữa vòng tròn")
                            .font(WordwayFonts.bodySmall)
                            .foregroundColor(WordwayColors.inkOnDark.opacity(0.75))
                    }
                    Spacer()
                    Button(action: onDismiss) {
                        WordwayIcon(glyph: .close, tint: WordwayColors.inkOnDark, size: 16)
                            .frame(width: 44, height: 44)
                            .background(WordwayColors.cameraGlass)
                            .clipShape(Circle())
                            .overlay(Circle().stroke(WordwayColors.cameraGlassStroke, lineWidth: 1))
                    }
                    .buttonStyle(.plain)
                }

                cropViewport()

                HStack(spacing: 12) {
                    Text("Thu phóng")
                        .font(WordwayFonts.labelChip)
                        .foregroundColor(WordwayColors.inkOnDark.opacity(0.85))
                    Slider(value: $zoom, in: 1.0...3.5)
                        .tint(WordwayColors.brandTangerine)
                    Text(String(format: "%.1fx", zoom))
                        .font(WordwayFonts.labelChip)
                        .monospacedDigit()
                        .foregroundColor(WordwayColors.brandTangerine)
                        .frame(width: 40, alignment: .trailing)
                }

                if let err = cropError {
                    WordwayNoticeBanner(text: err, isError: true)
                }

                HStack(spacing: 12) {
                    WordwaySecondaryButton(text: "Đặt lại", compact: true) {
                        withAnimation(.spring(response: 0.28, dampingFraction: 0.8)) {
                            zoom = 1.45
                            lastZoom = 1.45
                            panOffset = .zero
                            lastPanOffset = .zero
                        }
                    }

                    WordwayPrimaryButton(
                        text: isSaving ? "Đang cắt..." : "Áp dụng ảnh",
                        icon: .check,
                        tone: .tangerine,
                        compact: true,
                        enabled: !isSaving
                    ) {
                        applyCrop()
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
    }

    @ViewBuilder
    private func cropViewport() -> some View {
        let boxSize: CGFloat = 264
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
                                let maxPan = boxSize * (zoom - 1.0) * 0.5
                                let nx = max(-maxPan, min(maxPan, lastPanOffset.width + value.translation.width))
                                let ny = max(-maxPan, min(maxPan, lastPanOffset.height + value.translation.height))
                                panOffset = CGSize(width: nx, height: ny)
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

    private func applyCrop() {
        #if canImport(UIKit)
        guard !sourcePhotoUri.hasPrefix("demo://") else {
            onApplyCroppedUri(sourcePhotoUri)
            return
        }
        let sourceUrl: URL? = {
            if let url = URL(string: sourcePhotoUri), url.isFileURL {
                return url
            }
            if FileManager.default.fileExists(atPath: sourcePhotoUri) {
                return URL(fileURLWithPath: sourcePhotoUri)
            }
            return nil
        }()
        guard let url = sourceUrl else {
            cropError = "Không tìm thấy ảnh gốc để cắt."
            return
        }
        isSaving = true
        cropError = nil
        let boxSize: CGFloat = 264
        let centerX = max(0.05, min(0.95, 0.5 - (panOffset.width / max(1, boxSize * zoom))))
        let centerY = max(0.05, min(0.95, 0.5 - (panOffset.height / max(1, boxSize * zoom))))
        if let croppedUrl = IosPhotoCompressor.cropSquareObjectPhoto(
            sourceUrl: url,
            centerX: centerX,
            centerY: centerY,
            zoom: zoom,
            batterySaver: batterySaver
        ) {
            isSaving = false
            onApplyCroppedUri(croppedUrl.absoluteString)
        } else {
            isSaving = false
            cropError = "Không thể cắt ảnh này. Hãy thử chỉnh lại vùng chọn hoặc đóng hộp thoại."
        }
        #else
        onApplyCroppedUri(sourcePhotoUri)
        #endif
    }
}
