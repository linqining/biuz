package cn.zhupi.android.app.ui.common

import cn.zhupi.android.app.testing.ResourceStrings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HumanErrorTranslatorTest {

    init {
        // translateForkNotice 文案已收口资源（fork_created_human 既有键）：装 zh 解析器使
        // 「已创建派生会话」词面断言继续成立（translate 本体仍走 isEnglish 双语分支，不受影响）。
        AppStringsHolder.install(ResourceStrings.zh())
    }

    @Test
    fun casAndBaseRevisionErrorsMapToResyncAndRetry() {
        val raw = "RPCError(reasonCode=guard.stale, message=CAS commands require baseRevision and baseLogEpoch; stale revision 41 != 44)"
        val normal = HumanErrorTranslator.translate(raw, developerMode = false, isEnglish = false)
        assertEquals(HumanErrorCategory.CAS_STALE, normal.category)
        assertEquals(RecoveryActionKind.RESYNC_AND_RETRY, normal.actionKind)
        assertEquals("同步并重试", normal.actionLabel)
        assertEquals("会话已在其他设备更新，请同步最新进度后重试", normal.humanMessage)
        assertFalse(normal.inlineTechnicalVisible)
        assertEquals(raw, normal.technicalDetail)

        val dev = HumanErrorTranslator.translate(raw, developerMode = true, isEnglish = true)
        assertEquals(RecoveryActionKind.RESYNC_AND_RETRY, dev.actionKind)
        assertEquals("Sync & retry", dev.actionLabel)
        assertTrue(dev.inlineTechnicalVisible)
        assertEquals(raw, dev.technicalDetail)
    }

    @Test
    fun timeoutCancellationMapsToRetryWithHumanCopy() {
        val raw = "kotlinx.coroutines.TimeoutCancellationException: Timed out waiting for 15000 ms"
        val pres = HumanErrorTranslator.translate(raw, developerMode = false, isEnglish = false)
        assertEquals(HumanErrorCategory.TIMEOUT, pres.category)
        assertEquals(RecoveryActionKind.RETRY, pres.actionKind)
        assertEquals("重试", pres.actionLabel)
        assertFalse(pres.humanMessage.contains("TimeoutCancellationException"))
        assertEquals(raw, pres.technicalDetail)
    }

    @Test
    fun gitAndFileErrorsProduceActionableGuidance() {
        val lockPres = HumanErrorTranslator.translate(
            "Unable to create '/Users/dev/repo/.git/index.lock': File exists.",
            developerMode = false,
            isEnglish = false,
            domainHint = "git",
        )
        assertEquals(HumanErrorCategory.GIT_LOCK, lockPres.category)
        assertEquals(RecoveryActionKind.RETRY, lockPres.actionKind)
        assertFalse(lockPres.humanMessage.contains("/Users/dev"))

        val pushRejected = HumanErrorTranslator.translate(
            "error: failed to push some refs (non-fast-forward)",
            developerMode = false,
            isEnglish = false,
            domainHint = "git",
        )
        assertEquals(HumanErrorCategory.GIT_PUSH_REJECTED, pushRejected.category)
        assertEquals(RecoveryActionKind.NONE, pushRejected.actionKind)
        assertNull(pushRejected.actionLabel)

        val missingFile = HumanErrorTranslator.translate(
            "ENOENT: no such file or directory, open '/Users/dev/app/main.kt'",
            developerMode = false,
            isEnglish = true,
            domainHint = "file",
        )
        assertEquals(HumanErrorCategory.FILE_NOT_FOUND, missingFile.category)
        assertEquals(RecoveryActionKind.RETRY, missingFile.actionKind)
        assertEquals("File not found or moved on desktop", missingFile.humanMessage)
    }

    @Test
    fun taskGroupsFailureMapsToRetryCta() {
        val pres = HumanErrorTranslator.translate(
            "RPC fault: task-groups.read failed",
            developerMode = false,
            isEnglish = false,
            domainHint = "task_groups",
        )
        assertEquals(HumanErrorCategory.TASK_GROUPS, pres.category)
        assertEquals(RecoveryActionKind.RETRY, pres.actionKind)
        assertEquals("重试", pres.actionLabel)
        assertEquals("任务分组加载失败，请重试", pres.humanMessage)
    }

    @Test
    fun forkNoticeHidesRawUuidInNormalModeAndExposesInDevMode() {
        val rawId = "sess_01J9ABCDEF1234567890"
        val normal = HumanErrorTranslator.translateForkNotice(
            sessionId = rawId,
            developerMode = false,
            isEnglish = false,
        )
        assertEquals(RecoveryActionKind.OPEN_FORKED_SESSION, normal.actionKind)
        assertEquals("已创建派生会话", normal.humanMessage)
        assertFalse(normal.humanMessage.contains(rawId))
        assertFalse(normal.inlineTechnicalVisible)
        assertEquals(rawId, normal.targetSessionId)

        val dev = HumanErrorTranslator.translateForkNotice(
            sessionId = rawId,
            developerMode = true,
            isEnglish = true,
        )
        assertTrue(dev.humanMessage.contains(rawId))
        assertTrue(dev.inlineTechnicalVisible)
        assertEquals("Open", dev.actionLabel)
        assertNotNull(dev.technicalDetail)
    }
}
