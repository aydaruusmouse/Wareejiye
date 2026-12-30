package com.wareejiye.system

import com.wareejiye.system.data.SyncPlan
import com.wareejiye.system.data.SyncPlan.Row
import org.junit.Assert.assertEquals
import org.junit.Test

class SyncPlanTest {
    private val rows = (1..320).map { Row("customers:$it", "{\"id\":$it}") }

    @Test fun everythingIsSentOnceInSmallBatches() {
        val b = SyncPlan.pending(rows, emptyMap<String, Any>(), 150)
        assertEquals(listOf(150, 150, 20), b.map { it.size })
        assertEquals(rows.map { it.key }, b.flatten().map { it.key })
    }

    @Test fun resumesAfterAFailedBatch() {
        val done = rows.take(150).associate { it.key to it.hash }
        assertEquals(rows.drop(150).map { it.key }, SyncPlan.pending(rows, done, 150).flatten().map { it.key })
    }

    @Test fun onlyChangedRowsAreSentAgain() {
        val done = rows.associate { it.key to it.hash }
        assertEquals(0, SyncPlan.pending(rows, done).size)
        val changed = rows.toMutableList().also { it[4] = Row("customers:5", "{\"id\":5,\"name\":\"x\"}") }
        assertEquals(listOf("customers:5"), SyncPlan.pending(changed, done).flatten().map { it.key })
    }

    @Test fun removedRowsAreForgotten() =
        assertEquals(setOf("customers:1"), SyncPlan.stale(rows.drop(1), rows.map { it.key }.toSet()))
}
