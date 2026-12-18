import AVFoundation
import AVKit
import SwiftUI
import UIKit

/// The floating arrow over OsmAnd: iOS has no pop-ups over other apps (the Android app's arrow
/// pop-up), but picture-in-picture can float a small "video" over any app. The video here is the
/// arrow, redrawn whenever it changes. Once switched on, the arrow floats as soon as you leave the
/// app for OsmAnd; drag it where you want it, or tuck it against the edge of the screen.
@MainActor
final class PiPArrow: NSObject, ObservableObject, AVPictureInPictureSampleBufferPlaybackDelegate, AVPictureInPictureControllerDelegate {
    static let shared = PiPArrow()

    let layer = AVSampleBufferDisplayLayer()
    private var controller: AVPictureInPictureController?
    private var over: Bool?
    private var label = ""
    private var timer: Timer?

    @Published var enabled = UserDefaults.standard.bool(forKey: "pip.enabled") {
        didSet {
            UserDefaults.standard.set(enabled, forKey: "pip.enabled")
            setUp()
        }
    }
    @Published private(set) var isActive = false

    static var isSupported: Bool { AVPictureInPictureController.isPictureInPictureSupported() }

    override private init() {
        super.init()
        layer.videoGravity = .resizeAspect
    }

    /// Called once the layer is in a view on screen; PiP only starts from a visible layer.
    func setUp() {
        guard PiPArrow.isSupported else { return }
        if !enabled {
            controller?.stopPictureInPicture()
            controller = nil
            timer?.invalidate()
            timer = nil
            return
        }
        let session = AVAudioSession.sharedInstance()
        try? session.setCategory(.playback, mode: .default, options: [.mixWithOthers])
        try? session.setActive(true)
        if controller == nil {
            let c = AVPictureInPictureController(contentSource: .init(sampleBufferDisplayLayer: layer, playbackDelegate: self))
            c.canStartPictureInPictureAutomaticallyFromInline = true
            c.delegate = self
            controller = c
        }
        render()
        if timer == nil {
            // A fresh frame every second keeps the picture alive.
            timer = Timer.scheduledTimer(withTimeInterval: 1, repeats: true) { _ in
                Task { @MainActor in PiPArrow.shared.render() }
            }
        }
    }

    func startNow() { controller?.startPictureInPicture() }

    func update(over: Bool?, label: String) {
        guard over != self.over || label != self.label else { return }
        self.over = over
        self.label = label
        if enabled { render() }
    }

    private func render() {
        let size = CGSize(width: 240, height: 300)
        let content: AnyView
        if let over {
            content = AnyView(ArrowView(over: over, label: label, showUnit: true).padding(12))
        } else {
            content = AnyView(
                VStack(spacing: 8) {
                    Image(systemName: "gauge.with.dots.needle.33percent").font(.system(size: 64))
                    Text(Tracker.shared.isRunning ? "No zone" : "Not monitoring").font(.system(size: 26, weight: .semibold))
                }
                .foregroundStyle(.white)
            )
        }
        let renderer = ImageRenderer(content: content.frame(width: size.width, height: size.height).background(Color.black))
        renderer.scale = 2
        guard let cg = renderer.cgImage, let buffer = PiPArrow.sampleBuffer(from: cg) else { return }
        let renderer2 = layer.sampleBufferRenderer
        if renderer2.status == .failed { renderer2.flush() }
        renderer2.enqueue(buffer)
    }

    private static func sampleBuffer(from image: CGImage) -> CMSampleBuffer? {
        var pixel: CVPixelBuffer?
        let attrs: [CFString: Any] = [
            kCVPixelBufferCGImageCompatibilityKey: true,
            kCVPixelBufferCGBitmapContextCompatibilityKey: true,
            kCVPixelBufferIOSurfacePropertiesKey: [String: Any]()
        ]
        CVPixelBufferCreate(kCFAllocatorDefault, image.width, image.height, kCVPixelFormatType_32BGRA, attrs as CFDictionary, &pixel)
        guard let pixel else { return nil }
        CVPixelBufferLockBaseAddress(pixel, [])
        let ctx = CGContext(
            data: CVPixelBufferGetBaseAddress(pixel), width: image.width, height: image.height, bitsPerComponent: 8,
            bytesPerRow: CVPixelBufferGetBytesPerRow(pixel), space: CGColorSpaceCreateDeviceRGB(),
            bitmapInfo: CGImageAlphaInfo.premultipliedFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue
        )
        ctx?.draw(image, in: CGRect(x: 0, y: 0, width: image.width, height: image.height))
        CVPixelBufferUnlockBaseAddress(pixel, [])

        var format: CMVideoFormatDescription?
        CMVideoFormatDescriptionCreateForImageBuffer(allocator: kCFAllocatorDefault, imageBuffer: pixel, formatDescriptionOut: &format)
        guard let format else { return nil }
        var timing = CMSampleTimingInfo(
            duration: CMTime(value: 1, timescale: 1),
            presentationTimeStamp: CMClockGetTime(CMClockGetHostTimeClock()),
            decodeTimeStamp: .invalid
        )
        var sample: CMSampleBuffer?
        CMSampleBufferCreateReadyWithImageBuffer(
            allocator: kCFAllocatorDefault, imageBuffer: pixel, formatDescription: format,
            sampleTiming: &timing, sampleBufferOut: &sample
        )
        if let sample, let attachments = CMSampleBufferGetSampleAttachmentsArray(sample, createIfNecessary: true),
           CFArrayGetCount(attachments) > 0 {
            let dict = unsafeBitCast(CFArrayGetValueAtIndex(attachments, 0), to: CFMutableDictionary.self)
            CFDictionarySetValue(dict, Unmanaged.passUnretained(kCMSampleAttachmentKey_DisplayImmediately).toOpaque(),
                                 Unmanaged.passUnretained(kCFBooleanTrue).toOpaque())
        }
        return sample
    }

    // MARK: Playback delegate: a live picture that never ends and can't be paused.

    nonisolated func pictureInPictureController(_ c: AVPictureInPictureController, setPlaying playing: Bool) {}

    nonisolated func pictureInPictureControllerTimeRangeForPlayback(_ c: AVPictureInPictureController) -> CMTimeRange {
        CMTimeRange(start: .negativeInfinity, duration: .positiveInfinity)
    }

    nonisolated func pictureInPictureControllerIsPlaybackPaused(_ c: AVPictureInPictureController) -> Bool { false }

    nonisolated func pictureInPictureController(_ c: AVPictureInPictureController, didTransitionToRenderSize newRenderSize: CMVideoDimensions) {}

    nonisolated func pictureInPictureController(_ c: AVPictureInPictureController, skipByInterval skipInterval: CMTime, completion completionHandler: @escaping () -> Void) {
        completionHandler()
    }

    nonisolated func pictureInPictureControllerDidStartPictureInPicture(_ c: AVPictureInPictureController) {
        Task { @MainActor in PiPArrow.shared.isActive = true }
    }

    nonisolated func pictureInPictureControllerDidStopPictureInPicture(_ c: AVPictureInPictureController) {
        Task { @MainActor in PiPArrow.shared.isActive = false }
    }
}

/// Holds the picture-in-picture layer on the main screen; PiP can only start from a layer that is
/// on screen.
struct PiPLayerView: UIViewRepresentable {
    final class LayerView: UIView {
        override func layoutSubviews() {
            super.layoutSubviews()
            PiPArrow.shared.layer.frame = bounds
        }
    }

    func makeUIView(context: Context) -> UIView {
        let v = LayerView()
        v.layer.addSublayer(PiPArrow.shared.layer)
        DispatchQueue.main.async { PiPArrow.shared.setUp() }
        return v
    }

    func updateUIView(_ uiView: UIView, context: Context) {}
}
