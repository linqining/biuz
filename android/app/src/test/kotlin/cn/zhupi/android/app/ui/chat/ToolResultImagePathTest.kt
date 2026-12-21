package cn.zhupi.android.app.ui.chat

// 图片路径判定门（2026-11-27 用户「这种读取图片的看 web 怎么实现，应该要允许我
// 点击查看图片」）：Read 类工具卡按路径拉图前要判定「这路径是不是图片」。
//
// 扩展名表与上游 IMAGE_EXTENSION_TO_MEDIA_TYPE 同表（codeViewer.ts:181-192 共 10 项；
// 上游 map 含 svg，但 PreviewPane 的 getFileImageMediaType 明确排除 svg 走文本预览）。
// iOS ToolCallCardView.isImagePreviewPath 同构，本门两侧同断言。

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ToolResultImagePathTest {

    @Test
    fun recognizesUpstreamImageExtensions() {
        // 上游表的 9 个非 svg 项逐一命中
        for (ext in listOf("apng", "avif", "bmp", "gif", "ico", "jpeg", "jpg", "png", "webp")) {
            assertTrue(
                ToolDisplay.isImagePreviewPath("/tmp/shot.$ext"),
                "$ext 必须判为图片（上游 IMAGE_EXTENSION_TO_MEDIA_TYPE 同表）",
            )
        }
        // 大小写不敏感（用户截图里是 .PNG 徽标那种大写形态）
        assertTrue(ToolDisplay.isImagePreviewPath("/tmp/SHOT.PNG"))
        assertTrue(ToolDisplay.isImagePreviewPath("/tmp/a/b/c.JpEg"))
    }

    @Test
    fun rejectsSvgAndNonImages() {
        assertFalse(
            ToolDisplay.isImagePreviewPath("/tmp/icon.svg"),
            "svg 走文本预览（PreviewPane getFileImageMediaType 排除 svg），不按图片拉",
        )
        assertFalse(ToolDisplay.isImagePreviewPath("/tmp/main.swift"))
        assertFalse(ToolDisplay.isImagePreviewPath("/tmp/data.bin"))
        assertFalse(ToolDisplay.isImagePreviewPath("/tmp/notes.txt"))
        assertFalse(ToolDisplay.isImagePreviewPath("/tmp/noext"))
        assertFalse(ToolDisplay.isImagePreviewPath(""))
        assertFalse(ToolDisplay.isImagePreviewPath(null))
    }

    @Test
    fun handlesPathsAndDotsEdgeCases() {
        // 目录里带点但文件无扩展名 → 不是图片
        assertFalse(ToolDisplay.isImagePreviewPath("/a.b/c"))
        // 目录带图片名但文件是别的扩展名 → 以末段为准
        assertFalse(ToolDisplay.isImagePreviewPath("/tmp/png.dir/readme.md"))
        // 正常相对路径也认
        assertTrue(ToolDisplay.isImagePreviewPath("assets/logo.png"))
        // 末段以点结尾（".png/" 视作空扩展名）
        assertFalse(ToolDisplay.isImagePreviewPath("/tmp/x."))
        // 空白容错
        assertTrue(ToolDisplay.isImagePreviewPath("  /tmp/shot.png  "))
    }
}
