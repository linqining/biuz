package cn.zhupi.android.app.testing

import cn.zhupi.android.app.ui.chat.ChatViewModel
import cn.zhupi.android.app.ui.common.AppStringsHolder
import cn.zhupi.android.app.ui.common.CronHumanizer
import cn.zhupi.android.app.ui.screen.failureCopyFor
import cn.zhupi.android.connection.ConnectError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 非 UI 类文案解析口（AppStrings/AppStringsHolder + ResourceStrings 测试解析器）门禁：
 * - zh 默认 / en 切换 / 带参格式化（规则 3 最低覆盖）；
 * - strings_walk_nonui.xml 两语言键集完全一致（AGENTS §4.1 目录纪律）；
 * - CronHumanizer / ConnectFailureCopy / ChatViewModel 消费端 en 真值抽查。
 */
class WalkNonUiStringsGateTest {

    @Test
    fun resolverServesZhFromXmlCatalog() {
        val zh = ResourceStrings.zh()
        assertEquals("桌面端拒绝", zh.get(cn.zhupi.android.app.R.string.vm_desktop_rejected))
        assertEquals("每分钟", zh.get(cn.zhupi.android.app.R.string.cron_every_minute))
        assertEquals("登录门槛", zh.get(cn.zhupi.android.app.R.string.cf_relay_auth_required_badge))
    }

    @Test
    fun resolverServesEnFromCatalogAndSwitches() {
        val en = ResourceStrings.en()
        assertEquals("Desktop rejected", en.get(cn.zhupi.android.app.R.string.vm_desktop_rejected))
        assertEquals("Every minute", en.get(cn.zhupi.android.app.R.string.cron_every_minute))
        assertEquals(
            "Sign-in required",
            en.get(cn.zhupi.android.app.R.string.cf_relay_auth_required_badge),
        )
    }

    @Test
    fun resolverFormatsPositionalArgs() {
        assertEquals(
            "Fork 失败：boom",
            ResourceStrings.zh().get(cn.zhupi.android.app.R.string.vm_fork_failed_fmt, "boom"),
        )
        assertEquals(
            "Fork failed: boom",
            ResourceStrings.en().get(cn.zhupi.android.app.R.string.vm_fork_failed_fmt, "boom"),
        )
        assertEquals(
            "每 15 分钟",
            ResourceStrings.zh().get(cn.zhupi.android.app.R.string.cron_every_n_minutes, 15),
        )
        assertEquals(
            "Hourly at :05",
            ResourceStrings.en().get(cn.zhupi.android.app.R.string.cron_hourly_at_min, 5),
        )
    }

    @Test
    fun holderInstallSwitchesLanguageAtResolveTime() {
        AppStringsHolder.install(ResourceStrings.en())
        assertEquals("Every hour on the hour", CronHumanizer.describe("@hourly"))
        AppStringsHolder.install(ResourceStrings.zh())
        assertEquals("每小时整点", CronHumanizer.describe("@hourly"))
    }

    /** 两份 walk_nonui 目录键集必须完全一致（缺 en = en 态回退中文）。 */
    @Test
    fun walkNonUiCatalogsHaveIdenticalKeySets() {
        fun keys(dir: String): Set<String> {
            val file = sequenceOf(
                File("src/main/res/$dir/strings_walk_nonui.xml"),
                File("app/src/main/res/$dir/strings_walk_nonui.xml"),
            ).firstOrNull { it.isFile }
                ?: error("找不到 strings_walk_nonui.xml（workingDir=${File(".").absolutePath}）")
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
            val nodes = doc.getElementsByTagName("string")
            return buildSet { for (i in 0 until nodes.length) add(nodes.item(i).attributes.getNamedItem("name").nodeValue) }
        }
        val zh = keys("values")
        val en = keys("values-en")
        assertTrue(zh.isNotEmpty(), "zh 目录不应为空")
        assertEquals(zh, en, "walk_nonui zh/en 键集不一致：zh-only=${zh - en} en-only=${en - zh}")
    }

    /** CronHumanizer en 全分支真值（模板与 iOS 同句词条对齐）。 */
    @Test
    fun cronHumanizerOutputsEnglishForAllTemplateBranches() {
        val en = ResourceStrings.en()
        assertEquals("Every hour on the hour", CronHumanizer.describe("@hourly", en))
        assertEquals("Daily at 00:00", CronHumanizer.describe("@daily", en))
        assertEquals("Every Sun at 00:00", CronHumanizer.describe("@weekly", en))
        assertEquals("Day 1 of every month at 00:00", CronHumanizer.describe("@monthly", en))
        assertEquals("Every minute", CronHumanizer.describe("* * * * *", en))
        assertEquals("Every 15 min", CronHumanizer.describe("*/15 * * * *", en))
        assertEquals("Every 3 hr", CronHumanizer.describe("0 */3 * * *", en))
        assertEquals("Every 3 hr 5 min", CronHumanizer.describe("5 */3 * * *", en))
        assertEquals("Every hour on the hour", CronHumanizer.describe("0 * * * *", en))
        assertEquals("Hourly at :05", CronHumanizer.describe("5 * * * *", en))
        assertEquals("Daily at 09:30", CronHumanizer.describe("30 9 * * *", en))
        assertEquals("Weekdays at 09:00", CronHumanizer.describe("0 9 * * 1-5", en))
        assertEquals("Weekends at 21:30", CronHumanizer.describe("30 21 * * 0,6", en))
        assertEquals("Every Wed at 09:00", CronHumanizer.describe("0 9 * * 3", en))
        // 引号包裹的 ", " 分隔符由解析器剥外引号（aapt 同语义）
        assertEquals("Mon, Fri at 09:00", CronHumanizer.describe("0 9 * * 1,5", en))
        assertEquals("Day 1 of every month at 08:00", CronHumanizer.describe("0 8 1 * *", en))
        // zh 分支抽查（Phase2 既有断言之外的多分支）
        val zh = ResourceStrings.zh()
        assertEquals("每周三 09:00", CronHumanizer.describe("0 9 * * 3", zh))
        assertEquals("周一、周五 09:00", CronHumanizer.describe("0 9 * * 1,5", zh))
        assertEquals("每小时 5 分", CronHumanizer.describe("5 * * * *", zh))
        assertEquals("每 3 小时 5 分", CronHumanizer.describe("5 */3 * * *", zh))
        // 未识别表达式原样返回（不误译），空串哨兵不变
        assertEquals("complex-expr", CronHumanizer.describe("complex-expr", en))
        assertEquals("--", CronHumanizer.describe(null, en))
    }

    /** ConnectFailureCopy 经解析口出英文/中文；未登记 reason 落 unexpected-error 兜底。 */
    @Test
    fun connectFailureCopyResolvesThroughAppStrings() {
        val en = ResourceStrings.en()
        val relayAuth = failureCopyFor("relay-auth-required", en)
        assertEquals("Sign-in required", relayAuth.badge)
        assertEquals("Cloud relay requires signing in with a Z.ai account", relayAuth.title)
        assertEquals("Log in with Z.ai", relayAuth.action)
        assertEquals(2, relayAuth.nextSteps.size)

        val lan = failureCopyFor("lan-token-expired", en)
        assertEquals("Pairing token updated", lan.title)
        // desc 复用 connect_fail_s_lan_auth_body（同句既有键），action 复用 gate_rescan
        assertEquals("Scan again to pair", lan.action)

        val fallback = failureCopyFor("never-registered-reason", en)
        assertEquals("unexpected-error", fallback.reason)
        assertEquals("Unexpected error", fallback.badge)
        assertEquals("Retry", fallback.action)

        val zh = ResourceStrings.zh()
        val zhAuth = failureCopyFor("relay-auth-required", zh)
        assertEquals("登录门槛", zhAuth.badge)
        assertEquals("云中继需要登录 Z.ai 账号", zhAuth.title)
        assertEquals("登录 Z.ai 账号", zhAuth.action)
    }

    /** ChatViewModel 拒因兜底 / 斜杠提示经解析口出双语言（构造期取 holder，不冻结）。 */
    @Test
    fun chatViewModelCopyFollowsInjectedResolver() = runTest {
        val zhVm = ChatViewModel(
            conversationId = "sess-1",
            scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
            strings = ResourceStrings.zh(),
        )
        val zhFailure = zhVm.toggleGoalPause()
        assertTrue(zhFailure is ChatViewModel.ControlFailure.Rejected)
        assertEquals("当前会话没有可暂停的目标", zhFailure.text)

        val enVm = ChatViewModel(
            conversationId = "sess-1",
            scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
            strings = ResourceStrings.en(),
        )
        val enFailure = enVm.toggleGoalPause()
        assertTrue(enFailure is ChatViewModel.ControlFailure.Rejected)
        assertEquals("This conversation has no goal to pause", enFailure.text)
    }

    @Test
    fun chatViewModelSlashHintFollowsHolderAtConstruction() = runTest {
        AppStringsHolder.install(ResourceStrings.en())
        val enVm = ChatViewModel(
            conversationId = "sess-1",
            scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        enVm.updateDraft("/goal")
        assertFalse(enVm.send())
        val enHint = enVm.slashHint.value
        assertTrue(enHint is ChatViewModel.SlashHint.Raw)
        assertEquals("Enter a goal after /goal.", (enHint as ChatViewModel.SlashHint.Raw).text)

        // 还原 zh，避免污染同 JVM 后续用例的 holder 全局态
        AppStringsHolder.install(ResourceStrings.zh())
        val zhVm = ChatViewModel(
            conversationId = "sess-1",
            scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        zhVm.updateDraft("/goal")
        assertFalse(zhVm.send())
        val zhHint = zhVm.slashHint.value
        assertTrue(zhHint is ChatViewModel.SlashHint.Raw)
        assertEquals("请在 /goal 后输入目标内容。", (zhHint as ChatViewModel.SlashHint.Raw).text)
    }

    /** 兜底映射冒烟：ConnectError.RelayAuthRequired → relay-auth-required（en 解析下整卡为英文）。 */
    @Test
    fun connectErrorToCopyWholeCardIsEnglishUnderEnResolver() {
        val copy = cn.zhupi.android.app.ui.screen.failureCopyForConnectError(
            ConnectError.RelayAuthRequired,
            isRelay = true,
            strings = ResourceStrings.en(),
        )
        assertEquals("relay-auth-required", copy.reason)
        assertEquals("warning", copy.tone)
        assertEquals("Sign-in status", copy.detailLabel)
        assertFalse(copy.title.contains("云中继"))
    }
}
