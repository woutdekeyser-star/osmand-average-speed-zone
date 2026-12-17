import CoreLocation
import ImageIO
import Photos
import UIKit
import UniformTypeIdentifiers

/// Turns a photo from the camera into report evidence, as the Android app does:
/// - scaled down to at most 2048 pixels and turned upright;
/// - a band at the bottom with what it shows, the GPS position, its accuracy and the time;
/// - only GPS position and time written as EXIF data, nothing else;
/// - saved in the photo library (add-only access), and a copy kept in the
///   app's cache to attach to the report email.
enum ReportPhotos {
    private static let maxSide: CGFloat = 2048

    static var dir: URL {
        let d = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("photos")
        try? FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
        return d
    }

    static func fileName(camera: Int?, timeMillis: Int64) -> String {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "yyyyMMdd_HHmmss"
        let stamp = f.string(from: Date(timeIntervalSince1970: Double(timeMillis) / 1000))
        return "TC_\(stamp)_" + (camera.map { "camera\($0 + 1)" } ?? "sign") + ".jpg"
    }

    /// The processed photo kept for attaching to the email, or nil when the cache was cleared.
    static func sharedFile(_ name: String) -> URL? {
        let u = dir.appendingPathComponent(name)
        return FileManager.default.fileExists(atPath: u.path) ? u : nil
    }

    /// Processes the photo and saves it. Returns false when it could not be saved.
    static func process(_ image: UIImage, name: String, subject: String, location: CLLocation?, timeMillis: Int64) async -> Bool {
        let stamped = stamp(image, subject: subject, location: location, timeMillis: timeMillis)
        guard let data = jpeg(stamped, location: location, timeMillis: timeMillis) else { return false }
        let url = dir.appendingPathComponent(name)
        do { try data.write(to: url) } catch { return false }
        await saveToLibrary(url)
        return true
    }

    private static func stamp(_ image: UIImage, subject: String, location: CLLocation?, timeMillis: Int64) -> UIImage {
        let scale = min(1, maxSide / max(image.size.width, image.size.height))
        let size = CGSize(width: (image.size.width * scale).rounded(), height: (image.size.height * scale).rounded())
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        return UIGraphicsImageRenderer(size: size, format: format).image { ctx in
            image.draw(in: CGRect(origin: .zero, size: size)) // draw() applies the orientation: upright
            let text = max(size.width, size.height) / 48
            let band = text * 3.4
            UIColor(white: 0, alpha: 170 / 255).setFill()
            ctx.fill(CGRect(x: 0, y: size.height - band, width: size.width, height: band))
            let attrs: [NSAttributedString.Key: Any] = [.font: UIFont.systemFont(ofSize: text), .foregroundColor: UIColor.white]
            let f = DateFormatter()
            f.locale = Locale(identifier: "en_US_POSIX")
            f.dateFormat = "yyyy-MM-dd HH:mm:ss Z"
            let time = f.string(from: Date(timeIntervalSince1970: Double(timeMillis) / 1000))
            let whereText = location.map {
                String(format: "%.6f, %.6f", $0.coordinate.latitude, $0.coordinate.longitude) +
                    ($0.horizontalAccuracy >= 0 ? " ±\(Int($0.horizontalAccuracy)) m" : "")
            } ?? "no GPS position"
            let pad = text * 0.6
            ("Trajectcontrole report: \(subject)   \(time)" as NSString)
                .draw(at: CGPoint(x: pad, y: size.height - band + text * 0.3), withAttributes: attrs)
            (whereText as NSString).draw(at: CGPoint(x: pad, y: size.height - band + text * 1.7), withAttributes: attrs)
        }
    }

    /// JPEG with only GPS position and time as metadata.
    private static func jpeg(_ image: UIImage, location: CLLocation?, timeMillis: Int64) -> Data? {
        guard let cg = image.cgImage else { return nil }
        let data = NSMutableData()
        guard let dest = CGImageDestinationCreateWithData(data, UTType.jpeg.identifier as CFString, 1, nil) else { return nil }
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "yyyy:MM:dd HH:mm:ss"
        let date = f.string(from: Date(timeIntervalSince1970: Double(timeMillis) / 1000))
        var props: [CFString: Any] = [
            kCGImageDestinationLossyCompressionQuality: 0.88,
            kCGImagePropertyTIFFDictionary: [kCGImagePropertyTIFFDateTime: date],
            kCGImagePropertyExifDictionary: [kCGImagePropertyExifDateTimeOriginal: date]
        ]
        if let l = location {
            let lat = l.coordinate.latitude, lon = l.coordinate.longitude
            props[kCGImagePropertyGPSDictionary] = [
                kCGImagePropertyGPSLatitude: abs(lat), kCGImagePropertyGPSLatitudeRef: lat >= 0 ? "N" : "S",
                kCGImagePropertyGPSLongitude: abs(lon), kCGImagePropertyGPSLongitudeRef: lon >= 0 ? "E" : "W"
            ]
        }
        CGImageDestinationAddImage(dest, cg, props as CFDictionary)
        return CGImageDestinationFinalize(dest) ? data as Data : nil
    }

    /// Saves in the photo library. Only adding is asked for, so the app never sees other photos.
    private static func saveToLibrary(_ url: URL) async {
        let status = await PHPhotoLibrary.requestAuthorization(for: .addOnly)
        guard status == .authorized || status == .limited else { return }
        try? await PHPhotoLibrary.shared().performChanges {
            PHAssetCreationRequest.forAsset().addResource(with: .photo, fileURL: url, options: nil)
        }
    }
}
