#if DEBUG
import Foundation

/// 冷启动计时探针（**仅 DEBUG 构建**，Release 不编译；无诊断键、不落盘）。
///
/// 量「进程创建 → App.init → AppSession.init → 首帧 → 连上桌面」各阶段毫秒数，用于
/// 定位启动期耗时归属（首例：2026-12-19「进去白屏很久」，见 AGENTS.md §6 对应条目）。
/// 输出走 stdout 并即时 flush，行格式 `[launch] <事件> +<自进程创建起的 ms>`。读取方式：
/// - 真机：`xcrun devicectl device process launch --console --timeout 25 --device <udid> cn.zhupi.mobile`
///   （`--console` 只桥接 stdout 不含 stderr；**手机须点亮解锁**——熄屏态启动请求会挂起到超时）
/// - 模拟器：`xcrun simctl launch --console <udid> cn.zhupi.mobile`
/// 调用点全部在主线程（App.init / RootView 首帧 `.task` / AppSession 连接落点）。
@MainActor
enum LaunchProbe {
    /// 进程创建时刻（内核 p_starttime，微秒）；取不到时为 0（此时只打事件名不打时差）
    private static let processStartUS: Int64 = {
        var info = kinfo_proc()
        var size = MemoryLayout<kinfo_proc>.stride
        var mib: [Int32] = [CTL_KERN, KERN_PROC, KERN_PROC_PID, getpid()]
        guard sysctl(&mib, UInt32(mib.count), &info, &size, nil, 0) == 0, size > 0 else { return 0 }
        let tv = info.kp_proc.p_starttime
        return Int64(tv.tv_sec) * 1_000_000 + Int64(tv.tv_usec)
    }()

    /// 打一个启动里程碑
    static func mark(_ event: String) {
        guard processStartUS > 0, let sinceMS = sinceProcessStartMS() else {
            emit("[launch] \(event) +?ms\n")
            return
        }
        emit("[launch] \(event) +\(sinceMS)ms\n")
    }

    private static func sinceProcessStartMS() -> Int64? {
        var tv = timeval()
        guard gettimeofday(&tv, nil) == 0 else { return nil }
        let nowUS = Int64(tv.tv_sec) * 1_000_000 + Int64(tv.tv_usec)
        return max(0, (nowUS - processStartUS) / 1000)
    }

    /// 输出走 stdout 并即时 flush（`devicectl --console` 只桥接 stdout，不含 stderr；
    /// 管道态 stdio 为全缓冲，不 flush 会攒到进程退出才到）
    private static func emit(_ line: String) {
        fputs(line, stdout)
        fflush(stdout)
    }
}
#endif
