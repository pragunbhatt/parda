// Draws the app icon: a velvet curtain with प, the first letter of "Parda" in Hindi.
// Needs the free typeface Yatra One, from https://fonts.google.com/specimen/Yatra+One
//   swift mac/tools/icon.swift YatraOne-Regular.ttf Parda.iconset
//   iconutil -c icns Parda.iconset -o mac/Parda.icns
import AppKit
import CoreText

let a = CommandLine.arguments  // font file, output .iconset folder
CTFontManagerRegisterFontsForURL(URL(fileURLWithPath: a[1]) as CFURL, .process, nil)

func c(_ x: Int) -> NSColor {
    NSColor(
        srgbRed: CGFloat(x >> 16 & 255) / 255, green: CGFloat(x >> 8 & 255) / 255, blue: CGFloat(x & 255) / 255,
        alpha: 1)
}

func draw(_ px: Int) -> Data {
    let r = NSBitmapImageRep(
        bitmapDataPlanes: nil, pixelsWide: px, pixelsHigh: px, bitsPerSample: 8, samplesPerPixel: 4, hasAlpha: true,
        isPlanar: false, colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0)!
    NSGraphicsContext.current = NSGraphicsContext(bitmapImageRep: r)
    let s = CGFloat(px)
    let box = NSRect(x: s * 0.1, y: s * 0.1, width: s * 0.8, height: s * 0.8)
    NSBezierPath(roundedRect: box, xRadius: s * 0.18, yRadius: s * 0.18).addClip()
    let n = 7
    let w = box.width / CGFloat(n)
    for i in 0..<n {
        NSGradient(colors: [c(0x4A0F1E), c(0x9A2438), c(0x65162A), c(0x3A0A16)])!.draw(
            in: NSRect(x: box.minX + CGFloat(i) * w, y: box.minY, width: w + 1, height: box.height), angle: 0)
    }
    c(0xF3B95F).setFill()
    NSRect(x: box.minX, y: box.minY + s * 0.07, width: box.width, height: s * 0.02).fill()

    let t = NSAttributedString(
        string: "प",
        attributes: [.font: NSFont(name: "YatraOne-Regular", size: s * 0.58)!, .foregroundColor: c(0xFBE9D7)])
    let b = t.size()
    t.draw(at: NSPoint(x: (s - b.width) / 2, y: (s - b.height) / 2 + s * 0.02))
    return r.representation(using: .png, properties: [:])!
}
try! FileManager.default.createDirectory(atPath: a[2], withIntermediateDirectories: true)
for size in [16, 32, 128, 256, 512] {
    for k in [1, 2] {
        try! draw(size * k).write(to: URL(fileURLWithPath: "\(a[2])/icon_\(size)x\(size)\(k == 2 ? "@2x" : "").png"))
    }
}
