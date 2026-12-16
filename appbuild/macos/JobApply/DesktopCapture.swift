import ScreenCaptureKit
import ImageIO
import UniformTypeIdentifiers

// 在桥的后台队列中采一帧。输入区域均为以屏幕左上角为原点的逻辑点，原始像素不离开本进程。
enum DesktopCapture {
    static func jpeg(windowID: CGWindowID, bounds: CGRect, crop: CGRect, masks: [CGRect],
                     cancelled: () -> Bool) throws -> (image: String, width: Int, height: Int) {
        guard #available(macOS 14.0, *) else {
            throw DesktopError("窗口截图需要 macOS 14 或更高版本，可继续使用辅助功能观察。")
        }
        guard !bounds.isEmpty, !crop.isEmpty else {
            throw DesktopError("窗口或裁剪区域为空，请重新观察。")
        }
        let content: SCShareableContent = try wait(cancelled: cancelled) { done in
            SCShareableContent.getExcludingDesktopWindows(true, onScreenWindowsOnly: true, completionHandler: done)
        }
        guard let window = content.windows.first(where: { $0.windowID == windowID }),
              abs(window.frame.minX - bounds.minX) <= 2,
              abs(window.frame.minY - bounds.minY) <= 2,
              abs(window.frame.width - bounds.width) <= 2,
              abs(window.frame.height - bounds.height) <= 2 else {
            throw DesktopError("窗口已移动、缩放或不在屏幕上，请重新观察。")
        }
        let filter = SCContentFilter(desktopIndependentWindow: window)
        let config = SCStreamConfiguration()
        config.width = max(1, Int((bounds.width * CGFloat(filter.pointPixelScale)).rounded()))
        config.height = max(1, Int((bounds.height * CGFloat(filter.pointPixelScale)).rounded()))
        config.ignoreShadowsSingleWindow = true
        config.ignoreGlobalClipSingleWindow = true
        config.showsCursor = false
        // 开启子窗口可见，让下拉菜单、弹窗和打开/保存面板都能在截图里看清。
        if #available(macOS 14.2, *) { config.includeChildWindows = true }
        let raw: CGImage = try wait(cancelled: cancelled) { done in
            SCScreenshotManager.captureImage(contentFilter: filter, configuration: config, completionHandler: done)
        }
        guard !cancelled() else { throw DesktopError("已停止，未完成窗口截图。") }

        // 以采集的实际像素数换算 Retina 比例，长边上限 1600px，保持画面清晰且坐标映射一致。
        let sx = CGFloat(raw.width) / bounds.width
        let sy = CGFloat(raw.height) / bounds.height
        let scale = min(sx, sy, 1600 / max(crop.width, crop.height))
        let width = max(1, Int((crop.width * scale).rounded()))
        let height = max(1, Int((crop.height * scale).rounded()))

        let srcX = max(0, (crop.minX - bounds.minX) * sx)
        let srcY = max(0, (crop.minY - bounds.minY) * sy)
        let srcW = min(CGFloat(raw.width) - srcX, crop.width * sx)
        let srcH = min(CGFloat(raw.height) - srcY, crop.height * sy)
        guard srcW > 0, srcH > 0,
              let cropped = raw.cropping(to: CGRect(x: srcX, y: srcY, width: srcW, height: srcH)) else {
            throw DesktopError("无法裁剪窗口截图。")
        }

        guard let canvas = CGContext(data: nil, width: width, height: height, bitsPerComponent: 8,
                                     bytesPerRow: 0, space: CGColorSpaceCreateDeviceRGB(),
                                     bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue) else {
            throw DesktopError("无法创建窗口截图。")
        }
        canvas.interpolationQuality = .high
        canvas.scaleBy(x: CGFloat(width) / crop.width, y: CGFloat(height) / crop.height)
        canvas.draw(cropped, in: CGRect(origin: .zero, size: crop.size))

        // 仅精准遮蔽密码框矩形（CGContext 原点在左下角），向外扩两个输出像素避免插值漏边。
        if !masks.isEmpty {
            canvas.setFillColor(gray: 0.2, alpha: 1)
            let padX = 2 * crop.width / CGFloat(width)
            let padY = 2 * crop.height / CGFloat(height)
            for mask in masks where mask.intersects(crop) {
                let rect = CGRect(x: mask.minX - crop.minX,
                                  y: crop.maxY - mask.maxY,
                                  width: mask.width,
                                  height: mask.height)
                canvas.fill(rect.insetBy(dx: -padX, dy: -padY))
            }
        }

        let data = NSMutableData()
        guard let output = canvas.makeImage(),
              let jpeg = CGImageDestinationCreateWithData(data, UTType.jpeg.identifier as CFString, 1, nil) else {
            throw DesktopError("无法生成窗口截图。")
        }
        CGImageDestinationAddImage(jpeg, output, [kCGImageDestinationLossyCompressionQuality: 0.85] as CFDictionary)
        guard CGImageDestinationFinalize(jpeg) else { throw DesktopError("窗口截图编码失败。") }
        return (data.base64EncodedString(), width, height)
    }

    // 以 50ms 短步等待异步回调，保证用户停止或接管时能立即中断。
    private static func wait<T>(timeout: TimeInterval = 5, cancelled: () -> Bool,
                                _ start: (@escaping (T?, Error?) -> Void) -> Void) throws -> T {
        let semaphore = DispatchSemaphore(value: 0)
        let lock = NSLock()
        var value: T?
        start { result, _ in
            lock.withLock { value = result }
            semaphore.signal()
        }
        let deadline = Date().addingTimeInterval(timeout)
        while true {
            if cancelled() { throw DesktopError("已停止，未完成窗口截图。") }
            if semaphore.wait(timeout: .now() + .milliseconds(50)) == .success { break }
            if Date() >= deadline {
                throw DesktopError("获取窗口画面超时，请检查屏幕录制权限和窗口状态后重新观察。")
            }
        }
        if cancelled() { throw DesktopError("已停止，未完成窗口截图。") }
        guard let resolved = lock.withLock({ value }) else {
            throw DesktopError("无法获取窗口画面，请检查屏幕录制权限和窗口状态后重新观察。")
        }
        return resolved
    }
}
