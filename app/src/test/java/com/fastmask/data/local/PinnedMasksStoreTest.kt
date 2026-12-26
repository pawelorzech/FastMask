package com.fastmask.data.local

import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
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

    private class CountingDataStore(
        private val delegate: DataStore<Preferences>,
    ) : DataStore<Preferences> by delegate {
        var editCalls = 0
            private set
        var preferenceWriteCount = 0
            private set

        override suspend fun updateData(
            transform: suspend (t: Preferences) -> Preferences,
        ): Preferences {
            editCalls++
            return delegate.updateData { current ->
                val updated = transform(current)
                if (updated != current) {
                    preferenceWriteCount++
                }
                updated
            }
        }

        fun resetCounts() {
            editCalls = 0
            preferenceWriteCount = 0
        }
    }

    private fun countingStore(
        file: File = File(temp.newFolder("ds"), "pinned_masks.preferences_pb"),
    ): Pair<PinnedMasksStore, CountingDataStore> {
        val dataStore = PreferenceDataStoreFactory.create(
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
            produceFile = { file },
        )
        val counting = CountingDataStore(dataStore)
        return PinnedMasksStore(counting) to counting
    }

    private fun store(file: File = File(temp.newFolder("ds"), "pinned_masks.preferences_pb")): PinnedMasksStore =
        countingStore(file).first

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

    @Test
    fun `setPinned skips no-op writes for unpinned ids and already-pinned ids`() = runTest {
        val (store, counting) = countingStore()

        // Unpinning on an empty store performs no preference write.
        store.setPinned("owner-a", setOf("m1", "m2"), pinned = false)
        assertEquals(0, counting.preferenceWriteCount)
        assertEquals(emptySet<String>(), store.readPinnedIds("owner-a"))

        // Pinning writes once; re-pinning the same ids skips writing.
        store.setPinned("owner-a", setOf("m1", "m2"), pinned = true)
        assertEquals(1, counting.preferenceWriteCount)
        counting.resetCounts()

        store.setPinned("owner-a", setOf("m1", "m2"), pinned = true)
        assertEquals(0, counting.preferenceWriteCount)

        // Unpinning ids that are not pinned skips writing.
        store.setPinned("owner-a", setOf("m3", "m4"), pinned = false)
        assertEquals(0, counting.preferenceWriteCount)
        assertEquals(setOf("m1", "m2"), store.readPinnedIds("owner-a"))

        // Empty id set returns before touching DataStore.
        counting.resetCounts()
        store.setPinned("owner-a", emptySet(), pinned = false)
        assertEquals(0, counting.editCalls)
        assertEquals(0, counting.preferenceWriteCount)
    }

    @Test
    fun `unpinning for a different owner skips writing and preserves current owner pins`() = runTest {
        val (store, counting) = countingStore()
        store.setPinned("owner-a", setOf("m1", "m2"), pinned = true)
        counting.resetCounts()

        store.setPinned("owner-b", setOf("m1", "m2"), pinned = false)

        assertEquals(0, counting.preferenceWriteCount)
        assertEquals(setOf("m1", "m2"), store.readPinnedIds("owner-a"))
        assertEquals(emptySet<String>(), store.readPinnedIds("owner-b"))

        // Pinning for owner-b still replaces owner-a's entry.
        store.setPinned("owner-b", setOf("m3"), pinned = true)
        assertEquals(1, counting.preferenceWriteCount)
        assertEquals(setOf("m3"), store.readPinnedIds("owner-b"))
        assertEquals(emptySet<String>(), store.readPinnedIds("owner-a"))
    }
}
