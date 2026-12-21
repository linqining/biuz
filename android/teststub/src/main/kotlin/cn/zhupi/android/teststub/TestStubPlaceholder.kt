package cn.zhupi.android.teststub

/**
 * 占位类型：teststub 模块编译锚点（Ktor 本地替身服务器）。
 * 实装内容：E2ELoginStubServer 同构——协议握手/快照/增量/命令回执伪造，必须校验载荷形状
 * （strict 对拍，docs/Android开发交接.md §2.4/§9.1）。M1 同步开工，后续所有里程碑依赖它。
 */
object TestStubPlaceholder {
    const val MODULE: String = "teststub"
}
