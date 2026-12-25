package com.fastmask.data.repository

import com.fastmask.data.demo.demoMasks
import com.fastmask.domain.model.CreateMaskedEmailParams
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.UpdateMaskedEmailParams
import com.fastmask.domain.repository.MaskedEmailChange
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant

/**
 * Demo mode must treat parameters the way the real repository does, otherwise
 * it shows behaviour an account would never produce.
 */
class DemoMaskedEmailRepositoryImplTest {

    private val repository = DemoMaskedEmailRepositoryImpl()

    private suspend fun create(params: CreateMaskedEmailParams) =
        repository.createMaskedEmail(params).getOrThrow()

    @Test
    fun `create normalises the origin and turns blank fields into null`() = runTest {
        val mask = create(
            CreateMaskedEmailParams(
                forDomain = "Shop.Example.com/cart?x=1",
                description = "   ",
                emailPrefix = " ",
                url = "",
            )
        )

        assertEquals("https://shop.example.com", mask.forDomain)
        assertNull(mask.description)
        assertNull(mask.url)
        assertTrue("a blank prefix is generated instead", !mask.emailPrefix.isNullOrBlank())
    }

    @Test
    fun `create refuses an origin the real repository would refuse`() = runTest {
        val result = repository.createMaskedEmail(CreateMaskedEmailParams(forDomain = "ftp://example.com"))

        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun `update normalises the origin`() = runTest {
        val mask = create(CreateMaskedEmailParams(forDomain = "old.example.com"))

        repository.updateMaskedEmail(mask.id, UpdateMaskedEmailParams(forDomain = "NEW.example.com/page")).getOrThrow()

        assertEquals("https://new.example.com", repository.getMaskedEmail(mask.id).getOrThrow()!!.forDomain)
    }

    @Test
    fun `update with an empty url clears it and a null url leaves it`() = runTest {
        val mask = create(CreateMaskedEmailParams(url = "https://example.com/a"))

        repository.updateMaskedEmail(mask.id, UpdateMaskedEmailParams(description = "note")).getOrThrow()
        assertEquals("https://example.com/a", repository.getMaskedEmail(mask.id).getOrThrow()!!.url)

        repository.updateMaskedEmail(mask.id, UpdateMaskedEmailParams(url = "")).getOrThrow()
        assertNull(repository.getMaskedEmail(mask.id).getOrThrow()!!.url)
    }

    @Test
    fun `update with a new url sets it`() = runTest {
        val mask = create(CreateMaskedEmailParams(url = "https://example.com/a"))

        repository.updateMaskedEmail(mask.id, UpdateMaskedEmailParams(url = "https://example.com/b")).getOrThrow()

        assertEquals("https://example.com/b", repository.getMaskedEmail(mask.id).getOrThrow()!!.url)
    }

    @Test
    fun `update refuses an invalid origin and changes nothing`() = runTest {
        val mask = create(CreateMaskedEmailParams(forDomain = "example.com"))

        val result = repository.updateMaskedEmail(mask.id, UpdateMaskedEmailParams(forDomain = "ftp://x.example"))

        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
        assertEquals("https://example.com", repository.getMaskedEmail(mask.id).getOrThrow()!!.forDomain)
    }

    @Test
    fun `seed masks are dated relative to the moment they are built`() {
        val now = Instant.parse("2031-02-03T04:05:06Z")
        val stamps = timestamps(demoMasks(now))

        assertTrue("no seed is dated in the future", stamps.all { it <= now })
        assertTrue(
            "the newest seed is within the last day",
            Duration.between(stamps.max(), now) < Duration.ofDays(1),
        )

        val shifted = timestamps(demoMasks(now.plus(Duration.ofDays(100))))
        assertEquals(stamps.map { it.plus(Duration.ofDays(100)) }, shifted)
    }

    private fun timestamps(masks: List<MaskedEmail>): List<Instant> =
        masks.flatMap { listOfNotNull(it.createdAt, it.lastMessageAt) }

    @Test
    fun `reset dates the seeds from the given moment`() = runTest {
        val now = Instant.parse("2031-02-03T04:05:06Z")

        repository.reset(now)

        val stamps = timestamps(repository.getMaskedEmails().getOrThrow())
        assertTrue(stamps.all { it <= now })
        assertTrue(Duration.between(stamps.max(), now) < Duration.ofDays(1))
    }

    @Test
    fun `peekMaskedEmail returns existing demo mask synchronously and null for unknown id`() = runTest {
        val created = create(CreateMaskedEmailParams(description = "peek test"))

        assertEquals(created, repository.peekMaskedEmail(created.id))
        assertNull(repository.peekMaskedEmail("does-not-exist"))
    }

    @Test
    fun `updateMaskedEmails updates matching masks reports missing ids and emits changes once`() = runTest {
        val m1 = create(CreateMaskedEmailParams(state = EmailState.ENABLED))
        val m2 = create(CreateMaskedEmailParams(state = EmailState.ENABLED))
        var changes = 0
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { repository.changes.collect { changes++ } }

        val result = repository.updateMaskedEmails(
            mapOf(
                m1.id to UpdateMaskedEmailParams(state = EmailState.DISABLED),
                m2.id to UpdateMaskedEmailParams(state = EmailState.DISABLED),
                "missing" to UpdateMaskedEmailParams(state = EmailState.DISABLED),
            ),
        ).getOrThrow()

        assertEquals(setOf(m1.id, m2.id), result.succeededIds)
        assertEquals(setOf("missing"), result.failedIds)
        assertEquals(EmailState.DISABLED, repository.getMaskedEmail(m1.id).getOrThrow()?.state)
        assertEquals(EmailState.DISABLED, repository.getMaskedEmail(m2.id).getOrThrow()?.state)
        assertEquals(1, changes)
    }

    @Test
    fun `archiveMaskedEmails sets state to deleted for all matching masks`() = runTest {
        val m1 = create(CreateMaskedEmailParams(state = EmailState.ENABLED))
        val m2 = create(CreateMaskedEmailParams(state = EmailState.DISABLED))

        val result = repository.archiveMaskedEmails(listOf(m1.id, m2.id)).getOrThrow()

        assertEquals(setOf(m1.id, m2.id), result.succeededIds)
        assertTrue(result.failedIds.isEmpty())
        assertEquals(EmailState.DELETED, repository.getMaskedEmail(m1.id).getOrThrow()?.state)
        assertEquals(EmailState.DELETED, repository.getMaskedEmail(m2.id).getOrThrow()?.state)
    }

    @Test
    fun `updateMaskedEmails and archiveMaskedEmails emit BatchUpserted with updated demo masks`() = runTest {
        val m1 = create(CreateMaskedEmailParams(state = EmailState.ENABLED))
        val m2 = create(CreateMaskedEmailParams(state = EmailState.ENABLED))
        val changes = mutableListOf<MaskedEmailChange>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { repository.changes.collect { changes += it } }

        repository.updateMaskedEmails(
            mapOf(
                m1.id to UpdateMaskedEmailParams(state = EmailState.DISABLED, description = "bulk"),
                m2.id to UpdateMaskedEmailParams(state = EmailState.DISABLED),
                "missing" to UpdateMaskedEmailParams(state = EmailState.DISABLED),
            ),
        ).getOrThrow()

        assertEquals(1, changes.size)
        val batchUpdate = changes[0] as MaskedEmailChange.BatchUpserted
        assertEquals(setOf(m1.id, m2.id), batchUpdate.masks.map { it.id }.toSet())
        assertTrue(batchUpdate.masks.all { it.state == EmailState.DISABLED })
        assertEquals("bulk", batchUpdate.masks.first { it.id == m1.id }.description)

        repository.archiveMaskedEmails(listOf(m1.id, m2.id)).getOrThrow()

        assertEquals(2, changes.size)
        val batchArchive = changes[1] as MaskedEmailChange.BatchUpserted
        assertEquals(setOf(m1.id, m2.id), batchArchive.masks.map { it.id }.toSet())
        assertTrue(batchArchive.masks.all { it.state == EmailState.DELETED })
    }

    @Test
    fun `destroyMaskedEmails removes matching masks reports missing ids and emits BatchDestroyed`() = runTest {
        val m1 = create(CreateMaskedEmailParams(state = EmailState.PENDING))
        val m2 = create(CreateMaskedEmailParams(state = EmailState.PENDING))
        val changes = mutableListOf<MaskedEmailChange>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { repository.changes.collect { changes += it } }

        val result = repository.destroyMaskedEmails(listOf(m1.id, m2.id, "missing")).getOrThrow()

        assertEquals(setOf(m1.id, m2.id), result.succeededIds)
        assertEquals(setOf("missing"), result.failedIds)
        assertNull(repository.getMaskedEmail(m1.id).getOrThrow())
        assertNull(repository.getMaskedEmail(m2.id).getOrThrow())
        assertEquals(listOf(MaskedEmailChange.BatchDestroyed(setOf(m1.id, m2.id))), changes)
    }
}
