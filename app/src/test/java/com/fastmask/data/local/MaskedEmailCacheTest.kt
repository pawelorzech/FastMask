package com.fastmask.data.local

import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

class MaskedEmailCacheTest {

    private class FakeSnapshotFileStore : SnapshotFileStore {
        private var bytes: ByteArray? = null
        private var version: Long = 0L

        override fun fileStamp(): Pair<Long, Long>? =
            bytes?.let { it.size.toLong() to version }

        override fun readBytes(): ByteArray =
            bytes ?: error("snapshot absent")

        override fun writeAtomically(bytes: ByteArray): Pair<Long, Long> {
            this.bytes = bytes.copyOf()
            version++
            return bytes.size.toLong() to version
        }

        override fun delete() {
            bytes = null
            version++
        }
    }

    private val owner = "owner-a"
    private val takenAt = Instant.parse("2026-07-24T09:00:00Z")

    private fun mask(
        id: String,
        state: EmailState = EmailState.ENABLED,
        description: String? = "note-$id",
    ) = MaskedEmail(
        id = id,
        email = "$id@fastmail.com",
        state = state,
        forDomain = "https://example.com",
        description = description,
        createdBy = "FastMask",
        url = null,
        emailPrefix = id,
        createdAt = takenAt,
        lastMessageAt = null,
    )

    @Test
    fun `reverse-completing mutations on two different masks both apply`() = runTest {
        val cache = MaskedEmailCache(FakeSnapshotFileStore())
        cache.refresh(owner, takenAt) {
            Result.success(listOf(mask("m1", EmailState.ENABLED), mask("m2", EmailState.ENABLED)))
        }

        val gateA = CompletableDeferred<Unit>()
        val gateB = CompletableDeferred<Unit>()

        val jobA = launch {
            cache.mutate(
                owner = owner,
                recordKey = { "m1" },
                action = {
                    gateA.await()
                    Result.success(Unit)
                },
                patch = { list, _ ->
                    list.map { if (it.id == "m1") it.copy(state = EmailState.DISABLED) else it }
                },
            )
        }
        runCurrent() // A starts first (earlier ticket)

        val jobB = launch {
            cache.mutate(
                owner = owner,
                recordKey = { "m2" },
                action = {
                    gateB.await()
                    Result.success(Unit)
                },
                patch = { list, _ ->
                    list.map { if (it.id == "m2") it.copy(description = "updated-m2") else it }
                },
            )
        }
        runCurrent() // B starts second (later ticket)

        // B succeeds first, then A succeeds second.
        gateB.complete(Unit)
        jobB.join()
        gateA.complete(Unit)
        jobA.join()

        val masks = cache.read(owner)!!.masks.associateBy { it.id }
        assertEquals(
            "A's patch to m1 must not be discarded when B's patch to m2 finishes first",
            EmailState.DISABLED,
            masks.getValue("m1").state,
        )
        assertEquals("updated-m2", masks.getValue("m2").description)
    }

    @Test
    fun `reverse-completing mutations on the same mask preserve the newer mutation`() = runTest {
        val cache = MaskedEmailCache(FakeSnapshotFileStore())
        cache.refresh(owner, takenAt) {
            Result.success(listOf(mask("m1", EmailState.ENABLED, description = "initial")))
        }

        val gateOlder = CompletableDeferred<Unit>()
        val gateNewer = CompletableDeferred<Unit>()

        val olderJob = launch {
            cache.mutate(
                owner = owner,
                recordKey = { "m1" },
                action = {
                    gateOlder.await()
                    Result.success(Unit)
                },
                patch = { list, _ ->
                    list.map { if (it.id == "m1") it.copy(description = "older") else it }
                },
            )
        }
        runCurrent()

        val newerJob = launch {
            cache.mutate(
                owner = owner,
                recordKey = { "m1" },
                action = {
                    gateNewer.await()
                    Result.success(Unit)
                },
                patch = { list, _ ->
                    list.map { if (it.id == "m1") it.copy(description = "newer") else it }
                },
            )
        }
        runCurrent()

        gateNewer.complete(Unit)
        newerJob.join()
        gateOlder.complete(Unit)
        olderJob.join()

        assertEquals("newer", cache.read(owner)!!.masks.single().description)
    }

    @Test
    fun `older refresh completing after a newer mutation does not clobber the patch`() = runTest {
        val cache = MaskedEmailCache(FakeSnapshotFileStore())
        cache.refresh(owner, takenAt) {
            Result.success(listOf(mask("m1", EmailState.ENABLED)))
        }

        val refreshGate = CompletableDeferred<Unit>()
        val refreshJob = launch {
            cache.refresh(owner, takenAt.plusSeconds(10)) {
                refreshGate.await()
                Result.success(listOf(mask("m1", EmailState.ENABLED)))
            }
        }
        runCurrent()

        cache.mutate(
            owner = owner,
            recordKey = { "m1" },
            action = { Result.success(Unit) },
            patch = { list, _ ->
                list.map { if (it.id == "m1") it.copy(state = EmailState.DISABLED) else it }
            },
        )

        refreshGate.complete(Unit)
        refreshJob.join()

        assertEquals(EmailState.DISABLED, cache.read(owner)!!.masks.single().state)
    }

    @Test
    fun `older mutation completing after a newer refresh does not overwrite the refresh`() = runTest {
        val cache = MaskedEmailCache(FakeSnapshotFileStore())
        cache.refresh(owner, takenAt) {
            Result.success(listOf(mask("m1", EmailState.ENABLED, description = "v1")))
        }

        val mutateGate = CompletableDeferred<Unit>()
        val mutateJob = launch {
            cache.mutate(
                owner = owner,
                recordKey = { "m1" },
                action = {
                    mutateGate.await()
                    Result.success(Unit)
                },
                patch = { list, _ ->
                    list.map { if (it.id == "m1") it.copy(description = "stale-patch") else it }
                },
            )
        }
        runCurrent()

        cache.refresh(owner, takenAt.plusSeconds(10)) {
            Result.success(listOf(mask("m1", EmailState.ENABLED, description = "fresh-from-server")))
        }

        mutateGate.complete(Unit)
        mutateJob.join()

        assertEquals("fresh-from-server", cache.read(owner)!!.masks.single().description)
    }

    @Test
    fun `clear during an in-flight mutation drops the patch`() = runTest {
        val cache = MaskedEmailCache(FakeSnapshotFileStore())
        cache.refresh(owner, takenAt) {
            Result.success(listOf(mask("m1", EmailState.ENABLED)))
        }

        cache.mutate(
            owner = owner,
            recordKey = { "m1" },
            action = {
                cache.clear()
                Result.success(Unit)
            },
            patch = { list, _ ->
                list.map { if (it.id == "m1") it.copy(state = EmailState.DISABLED) else it }
            },
        )

        assertNull(cache.read(owner))
    }

    @Test
    fun `mutation without an existing snapshot writes nothing and does not block an earlier refresh`() = runTest {
        val cache = MaskedEmailCache(FakeSnapshotFileStore())
        val refreshGate = CompletableDeferred<Unit>()

        val refreshJob = launch {
            cache.refresh(owner, takenAt) {
                refreshGate.await()
                Result.success(listOf(mask("m1")))
            }
        }
        runCurrent()

        cache.mutate(
            owner = owner,
            recordKey = { "m2" },
            action = { Result.success(mask("m2")) },
            patch = { list, created -> list + created },
        )
        assertNull("mutation must not fabricate a partial snapshot", cache.read(owner))

        refreshGate.complete(Unit)
        refreshJob.join()

        assertEquals(listOf("m1"), cache.read(owner)?.masks?.map { it.id })
    }
}
