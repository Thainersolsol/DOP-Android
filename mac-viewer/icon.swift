// Draws the DOP icon (a phone in front of a monitor) as a 1024 px PNG.
import AppKit
let r = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: 1024, pixelsHigh: 1024, bitsPerSample: 8, samplesPerPixel: 4, hasAlpha: true, isPlanar: false, colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0)!
NSGraphicsContext.current = NSGraphicsContext(bitmapImageRep: r)
func c(_ v: Int) -> NSColor { NSColor(red: CGFloat(v >> 16 & 255) / 255, green: CGFloat(v >> 8 & 255) / 255, blue: CGFloat(v & 255) / 255, alpha: 1) }
func box(_ x: CGFloat, _ y: CGFloat, _ w: CGFloat, _ h: CGFloat, _ k: CGFloat) -> NSBezierPath { NSBezierPath(roundedRect: NSRect(x: x, y: 1024 - y - h, width: w, height: h), xRadius: k, yRadius: k) }
NSGradient(starting: c(0x17376F), ending: c(0x071430))!.draw(in: box(100, 100, 824, 824, 185), angle: -60)
c(0xC9D6EA).setFill(); box(405, 640, 120, 90, 0).fill(); c(0xE6EDF8).setFill(); box(330, 715, 270, 40, 20).fill()
NSColor.white.setFill(); box(215, 300, 500, 350, 40).fill()
NSGradient(starting: c(0x6FD3FF), ending: c(0x0A6ED8))!.draw(in: box(245, 330, 440, 290, 20), angle: -40)
c(0x0B1E3F).setFill(); box(590, 415, 235, 385, 52).fill(); NSColor.white.setFill(); box(610, 435, 195, 345, 38).fill()
NSGradient(starting: c(0x2C8DF0), ending: c(0x0A3FA0))!.draw(in: box(630, 455, 155, 305, 22), angle: -60)
NSColor.white.setFill(); box(675, 728, 65, 14, 7).fill()
try! r.representation(using: .png, properties: [:])!.write(to: URL(fileURLWithPath: CommandLine.arguments[1]))
