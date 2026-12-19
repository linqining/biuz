import Foundation

/// V-11 & P-11：文件路径中间省略与父目录提取工具
enum PathFormatter {
    /// 将长路径按目录段做中间省略，保留首段与末尾 `maxSegments - 1` 段。
    /// 例如：`maxSegments = 3` 时，`a/b/c/d/foo.swift` → `a/…/d/foo.swift`；
    /// `maxSegments = 2` 时，`packages/ui/src/foo.ts` → `packages/…/foo.ts`。
    static func middleTruncate(_ path: String, maxSegments: Int = 3) -> String {
        let trimmed = path.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return path }

        let normalized = trimmed.replacingOccurrences(of: "\\", with: "/")
        let hasLeadingSlash = normalized.hasPrefix("/")
        let segments = normalized.split(separator: "/", omittingEmptySubsequences: true).map(String.init)
        let cap = max(2, maxSegments)
        guard segments.count > cap else { return normalized }

        let head = segments[0]
        let tailCount = cap - 1
        let tail = segments.suffix(tailCount).joined(separator: "/")
        let joined = "\(head)/…/\(tail)"
        return hasLeadingSlash ? "/\(joined)" : joined
    }

    /// 先按目录段中间省略，若总字符数仍超过 `maxChars` 则在中间保留首尾字符以保证文件名与扩展名完整可读。
    static func middleTruncate(_ path: String, maxChars: Int) -> String {
        let segTruncated = middleTruncate(path, maxSegments: 3)
        let cap = max(12, maxChars)
        guard segTruncated.count > cap else { return segTruncated }
        let keepTail = max(6, (cap - 1) * 3 / 5)
        let keepHead = max(4, cap - 1 - keepTail)
        let head = segTruncated.prefix(keepHead)
        let tail = segTruncated.suffix(keepTail)
        return "\(head)…\(tail)"
    }

    /// 拆分弱化父目录与文件名（如 `packages/ui/index.ts` → `(parent: "ui", file: "index.ts")`）
    static func parentAndFile(_ path: String) -> (parent: String?, file: String) {
        let normalized = path
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .replacingOccurrences(of: "\\", with: "/")
        let segments = normalized.split(separator: "/", omittingEmptySubsequences: true).map(String.init)
        guard let last = segments.last else {
            return (nil, normalized)
        }
        if segments.count >= 2 {
            return (segments[segments.count - 2], last)
        }
        return (nil, last)
    }
}
