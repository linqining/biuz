package cn.zhupi.android.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Batch2DProtocolTests {

    @Test
    fun jsonValue_longValuePreserves64BitTimestampsAndByteSizes_whileIntValueRejectsOverflow() {
        val tsMs = 1_767_014_400_000L
        val fiveGiB = 5L * 1024L * 1024L * 1024L
        val tsVal = JSONValue.Double(tsMs.toDouble())
        val sizeVal = JSONValue.Double(fiveGiB.toDouble())

        assertEquals(tsMs, tsVal.longValue)
        assertEquals(fiveGiB, sizeVal.longValue)
        // intValue 越界必须返回 null，不再静默饱和为 Int.MAX_VALUE（1970-01-25 / 2 GiB）
        assertNull(tsVal.intValue)
        assertNull(sizeVal.intValue)
        assertEquals(42, JSONValue.Double(42.0).intValue)
        assertEquals(42L, JSONValue.Double(42.0).longValue)
        assertEquals(tsMs, JSONValue.Str(tsMs.toString()).longValue)
    }

    @Test
    fun ackActivationBarrier_stagingLimitMatchesUpstream1024() {
        assertEquals(1024, AckActivationBarrier.stagingLimit)
    }

    @Test
    fun commandSchemas_v420_setHighspeedMetricsAndHostTrustedFields() {
        assertTrue("setHighspeedMetrics" in CommandSchemas.knownTypes)
        assertTrue("setHighspeedMetrics" in CommandSchemas.rowTargetingCommands)
        assertFalse("setHighspeedMetrics" in CommandSchemas.commandsRequiringBaseRevision)

        val schema = CommandSchemas.payloadSchema("setHighspeedMetrics")
        val valid = JSONValue.Obj(
            mapOf(
                "target" to JSONValue.Obj(
                    mapOf("rowId" to JSONValue.Int(10), "entityId" to JSONValue.Str("row-10")),
                ),
                "regularTps" to JSONValue.Double(30.0),
                "outputTokens" to JSONValue.Int(512),
                "durationMs" to JSONValue.Double(2000.0),
                "highspeedTps" to JSONValue.Double(120.0),
                "savedDurationMs" to JSONValue.Double(1500.0),
            ),
        )
        assertTrue(PValidator.validate(valid, schema!!).isValid)

        for (field in listOf(
            "__zcodeTrustedV4Connection",
            "connectionId",
            "clientMode",
            "deliveryProfile",
            "subscriberScope",
            "workflowRunDeltas",
            "pluginDiscoveryUi",
            "historyFirst",
            "inputOrigin",
            "automationId",
            "toolDisallowlist",
        )) {
            assertTrue(field in CommandSchemas.trustedFieldDenyList, "missing host trusted field: $field")
        }
    }
}
