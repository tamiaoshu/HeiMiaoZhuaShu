import AppKit

guard let master = NSImage(contentsOfFile: CommandLine.arguments[1]) else {
    throw CocoaError(.fileReadCorruptFile)
}
let destination = URL(fileURLWithPath: CommandLine.arguments[2])

// 与「黑喵下崽」保持相同的留白。每种尺寸都从原稿缩放，避免连续缩放模糊小图。
for size in [16, 32, 128, 256, 512] {
    for scale in [1, 2] {
        let pixels = size * scale
        guard let bitmap = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: pixels, pixelsHigh: pixels,
            bitsPerSample: 8, samplesPerPixel: 4, hasAlpha: true, isPlanar: false,
            colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0),
              let context = NSGraphicsContext(bitmapImageRep: bitmap) else { throw CocoaError(.fileWriteUnknown) }
        NSGraphicsContext.saveGraphicsState()
        NSGraphicsContext.current = context
        context.imageInterpolation = .high
        let margin = (CGFloat(pixels) * 0.08).rounded()
        let canvas = NSRect(x: 0, y: 0, width: pixels, height: pixels)
        master.draw(in: canvas.insetBy(dx: margin, dy: margin))
        NSGraphicsContext.restoreGraphicsState()
        let suffix = scale == 2 ? "@2x" : ""
        let file = destination.appendingPathComponent("icon_\(size)x\(size)\(suffix).png")
        guard let png = bitmap.representation(using: .png, properties: [:]) else { throw CocoaError(.fileWriteUnknown) }
        try png.write(to: file)
    }
}
