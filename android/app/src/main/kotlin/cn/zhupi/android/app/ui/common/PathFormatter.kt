package cn.zhupi.android.app.ui.common

/**
 * V-11 & P-11：窄屏文件路径中间省略与父目录提取格式化器（与 iOS `PathFormatter.swift` 同构）。
 *
 * 保留顶层目录与末尾目录/文件名（如 `packages/ui/src/components/approvals/PlanCard.tsx` →
 * `packages/…/approvals/PlanCard.tsx`），既保留模块归属又绝不吞掉真实文件名与扩展名。
 */
object PathFormatter {

    /**
     * 将长路径按目录段做中间省略，保留首段与末尾 `maxSegments - 1` 段。
     */
    fun middleTruncate(path: String, maxSegments: Int = 3): String {
        val trimmed = path.trim()
        if (trimmed.isEmpty()) return path

        val normalized = trimmed.replace('\\', '/')
        val hasLeadingSlash = normalized.startsWith("/")
        val segments = normalized.split('/').filter { it.isNotEmpty() }
        val cap = maxSegments.coerceAtLeast(2)
        if (segments.size <= cap) return normalized

        val head = segments.first()
        val tailCount = cap - 1
        val tail = segments.takeLast(tailCount).joinToString("/")
        val joined = "$head/…/$tail"
        return if (hasLeadingSlash) "/$joined" else joined
    }

    /**
     * 先按目录段中间省略，若总字符数仍超过 `maxChars` 则在中间保留首尾字符以保证文件名与扩展名完整可读。
     */
    fun middleTruncateByChars(path: String, maxChars: Int = 32): String {
        val segTruncated = middleTruncate(path, maxSegments = 3)
        val cap = maxChars.coerceAtLeast(12)
        if (segTruncated.length <= cap) return segTruncated
        val keepTail = maxOf(6, (cap - 1) * 3 / 5)
        val keepHead = maxOf(4, cap - 1 - keepTail)
        return segTruncated.take(keepHead) + "…" + segTruncated.takeLast(keepTail)
    }

    /**
     * 拆分弱化父目录与文件名（如 `packages/ui/index.ts` → `("ui" to "index.ts")`；根文件 `"AGENTS.md"` → `(null to "AGENTS.md")`）。
     */
    fun parentAndFile(path: String): Pair<String?, String> {
        val normalized = path.trim().replace('\\', '/')
        val segments = normalized.split('/').filter { it.isNotEmpty() }
        val last = segments.lastOrNull() ?: return null to normalized
        return if (segments.size >= 2) {
            segments[segments.size - 2] to last
        } else {
            null to last
        }
    }
}
