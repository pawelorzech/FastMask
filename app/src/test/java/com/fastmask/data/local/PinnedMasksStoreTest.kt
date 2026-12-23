package com.fastmask.data.local

import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PinnedMasksStoreTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun store(file: File = File(temp.newFolder("ds"), "pinned_masks.preferences_pb")): PinnedMasksStore {
        val dataStore = PreferenceDataStoreFactory.create(
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
            produceFile = { file },
        )
        return PinnedMasksStore(dataStore)
    }

    @Test
    fun `pin and unpin persist for the same account owner`() = runTest {
        val file = File(temp.newFolder("persist"), "pinned_masks.preferences_pb")
        val firstStore = store(file)

        firstStore.setPinned("owner-a", "m1", true)
        assertTrue(firstStore.togglePinned("owner-a", "m2"))
        assertEquals(setOf("m1", "m2"), firstStore.pinnedIds { "owner-a" }.first())

        assertFalse(firstStore.togglePinned("owner-a", "m1"))
        assertEquals(setOf("m2"), firstStore.pinnedIds { "owner-a" }.first())
    }

    @Test
    fun `batch setPinned pins and unpins multiple ids in one edit`() = runTest {
        val store = store()

        store.setPinned("owner-a", setOf("m1", "m2", "m3"), pinned = true)
        assertEquals(setOf("m1", "m2", "m3"), store.pinnedIds { "owner-a" }.first())

        store.setPinned("owner-a", setOf("m1", "m3"), pinned = false)
        assertEquals(setOf("m2"), store.pinnedIds { "owner-a" }.first())

        store.setPinned("owner-a", setOf("m2"), pinned = false)
        assertEquals(emptySet<String>(), store.pinnedIds { "owner-a" }.first())
    }

    @Test
    fun `pins are isolated per hashed account owner`() = runTest {
        val store = store()
        store.setPinned("owner-a", "m1", true)

        assertEquals(emptySet<String>(), store.pinnedIds { "owner-b" }.first())
        assertEquals(emptySet<String>(), store.pinnedIds { null }.first())

        // Writing under a new owner replaces rather than merging the previous owner's IDs.
        store.setPinned("owner-b", "m2", true)
        assertEquals(setOf("m2"), store.pinnedIds { "owner-b" }.first())
        assertEquals(emptySet<String>(), store.pinnedIds { "owner-a" }.first())
    }

    @Test
    fun `prune removes stale ids not present in validIds`() = runTest {
        val store = store()
        store.setPinned("owner-a", "m1", true)
        store.setPinned("owner-a", "m2", true)
        store.setPinned("owner-a", "m3", true)

        store.prune("owner-a", setOf("m2", "m4"))

        assertEquals(setOf("m2"), store.pinnedIds { "owner-a" }.first())
    }

    @Test
    fun `clear wipes all persisted pinned ids`() = runTest {
        val store = store()
        store.setPinned("owner-a", "m1", true)

        store.clear()

        assertEquals(emptySet<String>(), store.pinnedIds { "owner-a" }.first())
    }
}
