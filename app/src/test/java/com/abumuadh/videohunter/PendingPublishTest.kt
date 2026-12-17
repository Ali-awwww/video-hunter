package com.abumuadh.videohunter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Clearing IS_PENDING after the copy must actually publish the row.
 * If the update affects 0 rows (row deleted mid-copy or provider
 * refused), the file stays pending and invisible to the library, so
 * the save must fail into the delete/fallback path instead of
 * announcing «تم التنزيل بنجاح» for a file nobody can see.
 */
class PendingPublishTest {

    @Test
    fun zeroUpdatedRowsIsFailureAndDeletesRow() {
        var deletes = 0
        try {
            publishPendingRow(clearPending = { 0 }, deleteRow = { deletes++ })
            fail("update==0 must be a save failure, not success")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("0 rows"))
        }
        assertEquals(1, deletes)
    }

    @Test
    fun oneUpdatedRowPublishesWithoutDelete() {
        var deletes = 0
        publishPendingRow(clearPending = { 1 }, deleteRow = { deletes++ })
        assertEquals(0, deletes)
    }

    @Test
    fun updateThrowingDeletesRowAndPropagates() {
        var deletes = 0
        try {
            publishPendingRow(
                clearPending = { throw SecurityException("provider refused") },
                deleteRow = { deletes++ },
            )
            fail("a throwing update must propagate as a save failure")
        } catch (e: SecurityException) {
            assertEquals("provider refused", e.message)
        }
        assertEquals(1, deletes)
    }
}
