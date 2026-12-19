import XCTest
import SwiftUI
import UIKit
@testable import ZCodeMobile

/// 朱批视觉令牌与排版阶守卫（Batch 2 对齐 Android `TypographyScaleGuardTest` / `MotionAndPaletteTest`）
final class TypographyAndPaletteGuardTests: XCTestCase {

    private func sourcesRoot() -> URL {
        // .../ios/UnitTests/TypographyAndPaletteGuardTests.swift -> .../ios/ZCodeMobileApp/Sources
        URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .appendingPathComponent("ZCodeMobileApp/Sources")
    }

    private func rgbaComponents(_ color: Color, style: UIUserInterfaceStyle) -> (r: CGFloat, g: CGFloat, b: CGFloat, a: CGFloat) {
        let resolved = UIColor(color).resolvedColor(with: UITraitCollection(userInterfaceStyle: style))
        var r: CGFloat = 0
        var g: CGFloat = 0
        var b: CGFloat = 0
        var a: CGFloat = 0
        resolved.getRed(&r, green: &g, blue: &b, alpha: &a)
        return (r, g, b, a)
    }

    func testBrandPaletteTokensAndLightBorderStrength() {
        let lightBg = rgbaComponents(T.bg, style: .light)
        XCTAssertEqual(Int(round(lightBg.r * 255)), 0xF7)
        XCTAssertEqual(Int(round(lightBg.g * 255)), 0xF3)
        XCTAssertEqual(Int(round(lightBg.b * 255)), 0xEC)

        let darkBg = rgbaComponents(T.bg, style: .dark)
        XCTAssertEqual(Int(round(darkBg.r * 255)), 0x17)
        XCTAssertEqual(Int(round(darkBg.g * 255)), 0x18)
        XCTAssertEqual(Int(round(darkBg.b * 255)), 0x1A)

        let seal = rgbaComponents(T.seal, style: .light)
        XCTAssertEqual(Int(round(seal.r * 255)), 0xD2)
        XCTAssertEqual(Int(round(seal.g * 255)), 0x40)
        XCTAssertEqual(Int(round(seal.b * 255)), 0x2E)

        let lightBorder = rgbaComponents(T.border, style: .light)
        XCTAssertEqual(lightBorder.a, 0.14, accuracy: 0.01, "浅色纸面描边应强至 14%")
    }

    func testNoHalfStepOrOffScaleTypographyTokens() throws {
        let root = sourcesRoot()
        let allowedSizes: Set<String> = ["10", "11", "12", "13", "14", "15", "16", "17", "22"]
        // V-11：同时拦截括号表达式如 `T.font((14.5))` 与 `T.fontSerif`
        let regex = try NSRegularExpression(pattern: #"T\.(?:font|fontSerif|mono)\(\s*\(*\s*([0-9]+(?:\.[0-9]+)?)"#)

        let enumerator = FileManager.default.enumerator(
            at: root,
            includingPropertiesForKeys: nil
        )
        var offenders: [String] = []
        while let fileURL = enumerator?.nextObject() as? URL {
            guard fileURL.pathExtension == "swift" else { continue }
            let content = try String(contentsOf: fileURL, encoding: .utf8)
            for (index, line) in content.components(separatedBy: .newlines).enumerated() {
                let ns = line as NSString
                let matches = regex.matches(in: line, range: NSRange(location: 0, length: ns.length))
                for match in matches where match.numberOfRanges >= 2 {
                    let size = ns.substring(with: match.range(at: 1))
                    if !allowedSizes.contains(size) {
                        offenders.append("\(fileURL.lastPathComponent):\(index + 1): \(line.trimmingCharacters(in: .whitespaces))")
                    }
                }
            }
        }
        XCTAssertTrue(
            offenders.isEmpty,
            "禁止 .5 半档与档外字号（允许 10/11/12/13/14/15/16/17/22）：\n" + offenders.joined(separator: "\n")
        )
    }

    func testMiniprogramStylesDroppedVioletAndAlignedBorder() throws {
        let repoRoot = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
        let wxss = try String(
            contentsOf: repoRoot.appendingPathComponent("miniprogram/app.wxss"),
            encoding: .utf8
        )
        XCTAssertFalse(wxss.contains("--color-violet"), "小程序色板不得残留 --color-violet")
        XCTAssertTrue(wxss.contains("--color-elevated: #faf7f0;"))
        XCTAssertTrue(wxss.contains("--color-border: rgba(23, 24, 26, 0.14);"))
    }

    func testChatErrorFormatterHidesTechnicalDetailsOutsideDeveloperMode() {
        let raw = "Cannot connect to API: write EPIPE"
        XCTAssertEqual(ChatErrorFormatter.displaySummary(raw, developerMode: true), raw)
        XCTAssertFalse(
            ChatErrorFormatter.displaySummary(raw, developerMode: false).contains("EPIPE"),
            "非开发者模式不应暴露 EPIPE"
        )

        let withPath = "读取失败 /Users/mac/secret-repo/file.txt"
        let stripped = ChatErrorFormatter.displaySummary(withPath, developerMode: false)
        XCTAssertFalse(stripped.contains("/Users/mac"), "非开发者模式应剥离桌面绝对路径")
        XCTAssertEqual(ChatErrorFormatter.displaySummary(withPath, developerMode: true), withPath)
    }
}
