package cn.zhupi.android.app.ui.common

import androidx.annotation.StringRes

/**
 * 非 UI 类（ChatViewModel / CronHumanizer / ConnectFailureCopy 等，无 Context 依赖）的
 * 用户可见文案解析口（UI 走查修复轮 2026-12-20：这些类的硬编码中文在英文 locale 直出）。
 *
 * - 生产：[cn.zhupi.android.app.MainActivity.attachBaseContext] 在**已包 locale 的 base
 *   context** 上装机（应用内语言档生效——应用内切 English 后这些类同步输出英文；
 *   Activity 重建时 attachBaseContext 重跑即刷新）。
 * - JVM 单测：`app/src/test/.../testing/ResourceStrings` 直接解析仓库 res XML 装机
 *   （中文只有 XML 一个真相源）。
 * - 未装机兜底（[AppStringsHolder.current] 默认值）：按 R.string id 反查资源名——
 *   只保证不崩、便于排障；生产路径恒先于任何组合/VM 构造完成装机。
 *
 * 门禁记录：UI 走查修复轮 2026-12-20（ChatViewModel/ConnectFailureCopy/CronHumanizer
 * 收口 + zh/en strings_walk_nonui 两表 + JVM 测试解析器 ResourceStrings）。
 */
fun interface AppStrings {
    fun get(@StringRes id: Int, vararg args: Any?): String
}

object AppStringsHolder {

    /** 当前生效解析口。默认值在**每次访问**时取——不在类加载期冻结。 */
    @Volatile
    var current: AppStrings = Fallback

    /** 生产装机入口（MainActivity.attachBaseContext）与测试安装共用。 */
    fun install(strings: AppStrings) {
        current = strings
    }

    /** 未装机兜底：回资源名（如 `vm_desktop_rejected`），绝不抛异常。 */
    private object Fallback : AppStrings {
        private val nameById: Map<Int, String> by lazy {
            runCatching {
                cn.zhupi.android.app.R.string::class.java.fields
                    .associate { it.getInt(null) to it.name }
            }.getOrDefault(emptyMap())
        }

        override fun get(id: Int, vararg args: Any?): String = nameById[id] ?: id.toString()
    }
}
