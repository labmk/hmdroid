package com.arzumani.hmdroid

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class AttentionTest {
    @Test fun redItemRequiresNonBlankDismissalReason() {
        val item = AttentionItem(Json.parseToJsonElement(
            """{"key":"health","severity":"red","ack":null}"""
        ).jsonObject)
        assertFalse(item.allowsAttentionReason(""))
        assertFalse(item.allowsAttentionReason(" \t"))
        assertTrue(item.allowsAttentionReason("Service restored"))
    }

    @Test fun launcherCountsDistinctActionableUnacknowledgedItems() {
        val snapshot = AttentionSnapshot.from(Json.parseToJsonElement("""
            {
              "summary":{"red":5,"yellow":9,"acked":3},
              "items":[
                {"key":"health","severity":"red","ack":null},
                {"key":"health","severity":"red","ack":null},
                {"key":"update","severity":"yellow","ack":null},
                {"key":"read","severity":"yellow","ack":{"by":"alice"}},
                {"key":"removed","severity":"red","ack":{"by":"alice","dismissed":true}},
                {"key":"future","severity":"informational","ack":null}
              ]
            }
        """.trimIndent()).jsonObject)
        assertEquals(listOf("health", "update"), snapshot.open.map { it.key })
        assertEquals(listOf("read"), snapshot.history.map { it.key })
        assertEquals(listOf("health", "update", "read", "future"), snapshot.items.map { it.key })
        assertTrue(snapshot.urgent)
    }
}
