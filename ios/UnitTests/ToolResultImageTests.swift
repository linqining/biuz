import XCTest
@testable import ZCodeMobile

/// 工具结果图片解析门（2026-11-27 用户「这种读取图片的看 web 怎么实现，应该要允许我
/// 点击查看图片」）。
///
/// Read 工具读图片时桌面把 `[Attached image/jpeg: Read image]` 写进 `output.text`，
/// 图片本体在 `output.display.media[]`（base64）——移动端此前完全不解析 display，
/// 用户只看到一行占位文字、点不开。
///
/// 权威形状【实证·上游仓 zcode-protocol-v4/toolDisplay.ts:110-120】：
/// `output.display = { kind:"cua", media:[{mimeType, data(base64, ≤349528 字符), artifactUri?}] (≤4) }`
/// 宽容口径【实证·cuaScreenshotDetails.ts:35-46】：media 也可能叫 images、display 也可能
/// 抬到行顶层。
final class ToolResultImageTests: XCTestCase {

    /// 1×1 PNG 的最小合法 base64（真实可解码）。
    private let onePixelPngBase64 =
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="

    private func toolRow(display: JSONValue?) -> [String: JSONValue] {
        var output: [String: JSONValue] = [
            // output.text 只有占位符——正是用户截图里那行文字
            "text": .string("[Attached image/jpeg: Read image]"),
        ]
        if let display { output["display"] = display }
        return [
            "rowId": .int(7),
            "kind": .string("toolCall"),
            "toolCallId": .string("tool-img-1"),
            "toolName": .string("Read"),
            "status": .string("success"),
            "inputText": .string("/tmp/zeus_entered.png"),
            "output": .object(output),
        ]
    }

    private func display(media: [JSONValue], key: String = "media") -> JSONValue {
        .object(["kind": .string("cua"), key: .array(media)])
    }

    func testAuthoritativeDisplayMedia() throws {
        let row = toolRow(display: display(media: [
            .object([
                "mimeType": .string("image/png"),
                "data": .string(onePixelPngBase64),
            ]),
        ]))
        let images = RemoteConversationStore.extractToolResultImages(row)
        XCTAssertEqual(images.count, 1, "output.display.media[] 的图片必须被解析出来")
        let image = try XCTUnwrap(images.first)
        XCTAssertEqual(image.mimeType, "image/png")
        XCTAssertNotNil(image.data, "base64 必须可解码")
        XCTAssertTrue(image.isRenderable)
        XCTAssertTrue(image.id.hasPrefix("img-image/png-"), "图片 id 须含 mime，实际：\(image.id)")
    }

    func testToleratesTopLevelDisplayAndImagesKey() {
        // 宽容口径：display 抬到行顶 + 键名写作 images
        let row: [String: JSONValue] = [
            "rowId": .int(8),
            "kind": .string("toolCall"),
            "toolName": .string("cua"),
            "status": .string("success"),
            "inputText": .string("screenshot"),
            "display": display(media: [
                .object([
                    "mimeType": .string("image/jpeg"),
                    "data": .string(onePixelPngBase64),
                ]),
            ], key: "images"),
        ]
        let images = RemoteConversationStore.extractToolResultImages(row)
        XCTAssertEqual(images.count, 1, "顶层 display.images 也要认")
        XCTAssertEqual(images.first?.mimeType, "image/jpeg")
    }

    func testSkipsNonImageAndUndecodable() {
        let row = toolRow(display: display(media: [
            // 非图片：video/pdf 有各自附件通道，混进来会渲染成坏图
            .object(["mimeType": .string("video/mp4"), "data": .string(onePixelPngBase64)]),
            // 非法 base64：必须被丢弃而不是渲染占位块
            .object(["mimeType": .string("image/png"), "data": .string("!!!not-base64!!!")]),
            // data 与 artifactUri 都没有：空条目不入列
            .object(["mimeType": .string("image/png")]),
        ]))
        XCTAssertEqual(
            RemoteConversationStore.extractToolResultImages(row), [],
            "非图片 / 坏 base64 / 空条目一律不入列（不渲染占位死块）")
    }

    func testEmptyWhenNoDisplay() {
        XCTAssertEqual(RemoteConversationStore.extractToolResultImages(toolRow(display: nil)), [])
        XCTAssertEqual(
            RemoteConversationStore.extractToolResultImages(toolRow(display: display(media: []))), [])
    }

    func testToolCallRowMessageCarriesImages() throws {
        // 端到端：行 → ChatMessage.toolCall.images（UI 层唯一数据源）
        let row = toolRow(display: display(media: [
            .object(["mimeType": .string("image/png"), "data": .string(onePixelPngBase64)]),
        ]))
        let message = RemoteConversationStore.toolCallRowMessage(
            row, rowId: 7, id: "row-7", includeRetryCursor: true)
        let call = try XCTUnwrap(message.toolCall)
        XCTAssertEqual(call.images.count, 1, "工具卡必须带上图片（用户点开查看的入口）")
        // output.text 仍是占位符——两处并存，不互相覆盖
        XCTAssertEqual(call.output, "[Attached image/jpeg: Read image]")
    }

    func testArtifactUriOnlyIsNotRenderable() {
        // 只有 artifactUri 没有 base64：当前不渲染（无按 ref 拉取的通道），但也不崩
        let row = toolRow(display: display(media: [
            .object([
                "mimeType": .string("image/png"),
                "artifactUri": .string("zcode-artifact://sess_x/img-1"),
            ]),
        ]))
        XCTAssertEqual(
            RemoteConversationStore.extractToolResultImages(row), [],
            "无 base64 的条目当前不可渲染，不入列")
    }

    // MARK: - 路径判定（Read 类工具按路径拉图的前置条件）

    /// 扩展名表与上游 `IMAGE_EXTENSION_TO_MEDIA_TYPE`（codeViewer.ts:181-192）同表，
    /// 排除 svg（PreviewPane getFileImageMediaType 让 svg 走文本预览）。
    func testIsImagePreviewPathRecognizesUpstreamExtensions() {
        for ext in ["apng", "avif", "bmp", "gif", "ico", "jpeg", "jpg", "png", "webp"] {
            XCTAssertTrue(
                ToolCallCardView.isImagePreviewPath("/tmp/shot.\(ext)"),
                "\(ext) 必须判为图片（上游 IMAGE_EXTENSION_TO_MEDIA_TYPE 同表）")
        }
        // 大小写不敏感（用户截图里 .PNG 徽标那种大写形态）
        XCTAssertTrue(ToolCallCardView.isImagePreviewPath("/tmp/SHOT.PNG"))
        XCTAssertTrue(ToolCallCardView.isImagePreviewPath("/tmp/a/b/c.JpEg"))
    }

    func testIsImagePreviewPathRejectsSvgAndNonImages() {
        XCTAssertFalse(
            ToolCallCardView.isImagePreviewPath("/tmp/icon.svg"),
            "svg 走文本预览，不按图片拉")
        XCTAssertFalse(ToolCallCardView.isImagePreviewPath("/tmp/main.swift"))
        XCTAssertFalse(ToolCallCardView.isImagePreviewPath("/tmp/data.bin"))
        XCTAssertFalse(ToolCallCardView.isImagePreviewPath("/tmp/noext"))
        XCTAssertFalse(ToolCallCardView.isImagePreviewPath(""))
        // 目录带点但文件无扩展名
        XCTAssertFalse(ToolCallCardView.isImagePreviewPath("/a.b/c"))
        // 以点结尾 → 空扩展名
        XCTAssertFalse(ToolCallCardView.isImagePreviewPath("/tmp/x."))
        // 相对路径照认
        XCTAssertTrue(ToolCallCardView.isImagePreviewPath("assets/logo.png"))
    }

    func testBase64ToleratesWhitespace() {
        let spaced = onePixelPngBase64.enumerated().reduce(into: "") { acc, pair in
            acc.append(pair.element)
            if pair.offset % 16 == 15 { acc.append("\n") }
        }
        let image = ToolCallImage(
            id: "t", mimeType: "image/png", base64: spaced, artifactUri: nil)
        XCTAssertNotNil(image.data, "带换行的 base64 必须能解（wire 可能按行折行）")
        let bad = ToolCallImage(
            id: "t2", mimeType: "image/png", base64: "@@not-base64@@", artifactUri: nil)
        XCTAssertNil(bad.data, "非法 base64 返回 nil 而不是崩")
    }
}
