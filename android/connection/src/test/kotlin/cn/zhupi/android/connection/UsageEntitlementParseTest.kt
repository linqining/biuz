package cn.zhupi.android.connection

// 权益/额度/桌面设置解析单测（迁移自原孤儿 RemoteUsageStatsStore，直测生产代码 AppSession + RemoteDesktopSettings）：
// - 额度窗口 type+unit+number 三元组匹配（含 CREDIT_LIMIT 同族 + 大小写不敏感）；
// - percentage（0–100 已用百分数 → clamp(100 − pct)）与缺 percentage 时不拿 remaining/number 误算；
// - getEntitlementSnapshot 回执（禁找不存在的 entitlements[]，档位 = quota.level，条目 = subscription.details[]）；
// - getCodingPlanResetStatus 两组卡（5h/周分组不合并）；
// - parseDesktopSettingEntries 标量过滤（对象/数组跳过）。

import cn.zhupi.android.protocol.JSONValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UsageEntitlementParseTest {

    private fun obj(vararg pairs: Pair<String, JSONValue?>): JSONValue {
        val map = LinkedHashMap<String, JSONValue>()
        for ((k, v) in pairs) {
            if (v != null) map[k] = v
        }
        return JSONValue.Obj(map)
    }

    private fun limit(
        type: String,
        unit: Int,
        number: Int? = null,
        extra: List<Pair<String, JSONValue?>> = emptyList(),
    ): JSONValue = obj(
        "type" to JSONValue.Str(type),
        "unit" to JSONValue.Int(unit),
        "number" to number?.let { JSONValue.Int(it) },
        *extra.toTypedArray(),
    )

    @Test
    fun quotaWindows_tripleMatch_orderIndependent() {
        val quota = obj(
            "level" to JSONValue.Str("max"),
            "limits" to JSONValue.Arr(
                listOf(
                    limit("TOKENS_LIMIT", 6, extra = listOf("percentage" to JSONValue.Int(40), "nextResetTime" to JSONValue.Double(1_767_000_000_000.0))),
                    limit("TIME_LIMIT", 5, 1, extra = listOf("percentage" to JSONValue.Int(10))),
                    limit("TOKENS_LIMIT", 3, 5, extra = listOf("percentage" to JSONValue.Int(80), "nextResetTime" to JSONValue.Double(1_767_014_400_000.0))),
                    limit("TOKENS_LIMIT", 3, 12, extra = listOf("percentage" to JSONValue.Int(1))),
                ),
            ),
        )
        val windows = AppSession.parseQuotaWindows(quota)
        assertEquals(listOf("5 小时", "每周", "工具调用"), windows.map { it.label })
        val fiveHour = windows[0]
        assertEquals(80.0, fiveHour.percentUsed!!, 1e-9)
        assertEquals(0.2, fiveHour.percentRemaining!!, 1e-9)
        assertNotNull(fiveHour.resetsAtText)
        assertEquals(0.9, windows[2].percentRemaining!!, 1e-9)
    }

    @Test
    fun quotaWindows_creditLimitMatchesTokensLimit_andClampsRange() {
        val quota = obj(
            "limits" to JSONValue.Arr(
                listOf(limit("CREDIT_LIMIT", 3, 5, extra = listOf("percentage" to JSONValue.Int(115)))),
            ),
        )
        val window = AppSession.parseQuotaWindows(quota).single()
        assertEquals("5 小时", window.label)
        assertEquals(0.0, window.percentRemaining!!, 1e-9)
        assertEquals(100.0, window.percentUsed!!, 1e-9)
    }

    @Test
    fun quotaWindows_countWindowWithoutPercentage_keepsUsedLimitAndDoesNotMiscomputeRemainingOverNumber() {
        // F8 上游裁决（codingPlanQuotaPresentation.ts:66-74）：number 是窗口时长而非总配额，
        // 缺 percentage 时绝不拿 remaining/number*100 误算；仅保留 currentValue/usage 计数。
        val quota = obj(
            "limits" to JSONValue.Arr(
                listOf(
                    limit(
                        "TIME_LIMIT", 5, 1,
                        extra = listOf(
                            "currentValue" to JSONValue.Int(20),
                            "usage" to JSONValue.Int(50),
                            "remaining" to JSONValue.Double(30.0),
                            "nextResetTime" to JSONValue.Double(1_767_000_000_000.0),
                        ),
                    ),
                ),
            ),
        )
        val window = AppSession.parseQuotaWindows(quota).single()
        assertEquals("工具调用", window.label)
        assertEquals(20, window.used)
        assertEquals(50, window.limit)
        assertEquals("条", window.unit)
        // percentage 缺席时 percentUsed 保持 null（绝不误算 remaining/number*100）；
        // percentRemaining 由 CodingPlanQuotaWindow 按 (usage-currentValue)/usage = 30/50 推导
        assertNull(window.percentUsed)
        assertEquals(0.6, window.percentRemaining!!, 1e-9)
    }

    @Test
    fun quotaWindows_unknownEntries_genericRowsCappedAtThree() {
        val quota = obj(
            "limits" to JSONValue.Arr(
                listOf(
                    limit("MYSTERY_A", 9, extra = listOf("percentage" to JSONValue.Int(1))),
                    limit("MYSTERY_B", 9, extra = listOf("percentage" to JSONValue.Int(2))),
                    limit("MYSTERY_C", 9, extra = listOf("percentage" to JSONValue.Int(3))),
                    limit("MYSTERY_D", 9, extra = listOf("percentage" to JSONValue.Int(4))),
                ),
            ),
        )
        val windows = AppSession.parseQuotaWindows(quota)
        assertEquals(3, windows.size)
        assertEquals(listOf("MYSTERY_A", "MYSTERY_B", "MYSTERY_C"), windows.map { it.label })
    }

    @Test
    fun quotaWindows_typeCaseInsensitive_andNullGuard() {
        val quota = obj(
            "limits" to JSONValue.Arr(
                listOf(limit("tokens_limit", 6, extra = listOf("percentage" to JSONValue.Int(50)))),
            ),
        )
        assertEquals(listOf("每周"), AppSession.parseQuotaWindows(quota).map { it.label })
        assertNull(AppSession.codingPlanRemainingPercent(null))
        assertNull(AppSession.codingPlanRemainingPercent(obj("number" to JSONValue.Int(0)).objectValue))
    }

    @Test
    fun entitlementSnapshot_tierFromQuotaLevel_detailsFromSubscription() {
        val json = obj(
            "provider" to JSONValue.Str("zai"),
            "authenticated" to JSONValue.Bool(true),
            "quota" to obj("level" to JSONValue.Str("max")),
            "subscription" to obj(
                "details" to JSONValue.Arr(
                    listOf(
                        obj(
                            "productName" to JSONValue.Str("GLM Coding Pro"),
                            "productId" to JSONValue.Str("plan-001"),
                            "expireTime" to JSONValue.Str("2099-01-01T00:00:00Z"),
                        ),
                        obj("productId" to JSONValue.Str("plan-002")),
                    ),
                ),
            ),
            "remaining" to JSONValue.Str("1,234,567"),
            "mcpQuota" to obj("aggregate" to obj("percentage" to JSONValue.Int(25))),
            "entitlements" to JSONValue.Arr(listOf(obj("name" to JSONValue.Str("不该出现的条目")))),
        )
        val info = AppSession.parseEntitlementSnapshot(json)
        assertEquals("max", info.tier)
        assertEquals(2, info.entitlements.size)
        assertEquals("GLM Coding Pro", info.entitlements[0].name)
        assertTrue(info.entitlements[0].detail!!.contains("前有效"))
        assertEquals("plan-002", info.entitlements[1].name)
        assertEquals("1,234,567", info.remainingText)
        assertNotNull(info.mcpQuotaAggregate)
    }

    @Test
    fun entitlementSnapshot_authenticatedFalse_andExpiredFiltered() {
        val unauth = AppSession.parseEntitlementSnapshot(
            obj(
                "authenticated" to JSONValue.Bool(false),
                "quota" to obj("level" to JSONValue.Str("free")),
                "subscription" to obj(
                    "details" to JSONValue.Arr(listOf(obj("productName" to JSONValue.Str("不应出现")))),
                ),
            ),
        )
        assertEquals(0, unauth.entitlements.size)
        assertEquals("free", unauth.tier)

        val mixed = AppSession.parseEntitlementSnapshot(
            obj(
                "unavailableReason" to JSONValue.Str("no_plan"),
                "subscription" to obj(
                    "details" to JSONValue.Arr(
                        listOf(
                            obj("productName" to JSONValue.Str("已过期套餐"), "expireTime" to JSONValue.Str("2001-01-01T00:00:00Z")),
                            obj("productName" to JSONValue.Str("在期套餐"), "expireTime" to JSONValue.Double(4_102_444_800_000.0)),
                        ),
                    ),
                ),
            ),
        )
        assertTrue(mixed.noPlan)
        assertEquals(listOf("在期套餐"), mixed.entitlements.map { it.name })
        assertEquals("在期套餐", mixed.tier)
    }

    @Test
    fun resetStatus_groupsCountAndEarliestAndHistory() {
        val dict = obj(
            "availableFiveHourResets" to JSONValue.Arr(
                listOf(
                    obj("expireAt" to JSONValue.Double(1_767_050_000_000.0)),
                    obj("expireAt" to JSONValue.Double(1_767_010_000_000.0)),
                ),
            ),
            "availableWeekResets" to JSONValue.Arr(
                listOf(obj("expireAt" to JSONValue.Double(1_767_300_000_000.0))),
            ),
            "latestFiveHourResetHistory" to obj("usedAt" to JSONValue.Double(1_766_900_000_000.0)),
            "latestWeekResetHistory" to obj("usedAt" to JSONValue.Double(1_766_500_000_000.0)),
        ).objectValue!!
        val cards = AppSession.parseResetStatus(dict)
        assertEquals(2, cards.fiveHourCount)
        assertEquals(1, cards.weekCount)
        assertNotNull(cards.fiveHourEarliestText)
        assertNotNull(cards.weekEarliestText)
        assertTrue(cards.fiveHourEarliestText != cards.weekEarliestText)
        assertNotNull(cards.lastFiveHourUsedText)
        assertNotNull(cards.lastWeekUsedText)
    }

    @Test
    fun desktopSettingEntries_scalarOnly_objectAndArraySkipped() {
        val entries = parseDesktopSettingEntries(
            obj(
                "shortcutBindings" to JSONValue.Arr(emptyList()),
                "providerFamilyConnectionSelections" to obj("x" to JSONValue.Str("y")),
                "httpProxy" to JSONValue.Str("http://127.0.0.1:7890"),
                "desktopZoomLevel" to JSONValue.Int(2),
            ),
        )
        assertEquals(listOf("httpProxy", "desktopZoomLevel"), entries.map { it.key })
    }
}
