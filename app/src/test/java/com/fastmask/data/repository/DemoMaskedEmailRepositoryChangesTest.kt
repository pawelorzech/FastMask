package com.fastmask.data.repository

import com.fastmask.domain.model.CreateMaskedEmailParams
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.UpdateMaskedEmailParams
import com.fastmask.domain.repository.MaskedEmailChange
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DemoMaskedEmailRepositoryChangesTest {

    @Test
    fun `every successful demo mutation announces a typed change and a failed one does not`() = runTest {
        val repo = DemoMaskedEmailRepositoryImpl()
        val changes = mutableListOf<MaskedEmailChange>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { repo.changes.collect { changes += it } }
        val id = repo.getMaskedEmails().getOrThrow().first().id

        repo.updateMaskedEmail("missing", UpdateMaskedEmailParams(state = EmailState.DISABLED))
        repo.archiveMaskedEmail("missing")
        repo.destroyMaskedEmail("missing")
        assertEquals(0, changes.size)

        val created = repo.createMaskedEmail(CreateMaskedEmailParams()).getOrThrow()
        assertEquals(1, changes.size)
        assertEquals(MaskedEmailChange.Upserted(created), changes[0])

        val updated = repo.updateMaskedEmail(id, UpdateMaskedEmailParams(state = EmailState.DISABLED)).getOrThrow()!!
        assertEquals(2, changes.size)
        assertEquals(MaskedEmailChange.Upserted(updated), changes[1])

        val archived = repo.archiveMaskedEmail(id).getOrThrow()!!
        assertEquals(3, changes.size)
        assertEquals(MaskedEmailChange.Upserted(archived), changes[2])

        repo.destroyMaskedEmail(id)
        assertEquals(4, changes.size)
        assertEquals(MaskedEmailChange.Destroyed(id), changes[3])

        repo.reseed()
        assertEquals(5, changes.size)
        assertTrue(changes[4] is MaskedEmailChange.FullRefresh)
    }

    @Test
    fun `bulk demo updates emit BatchUpserted instead of FullRefresh`() = runTest {
        val repo = DemoMaskedEmailRepositoryImpl()
        val changes = mutableListOf<MaskedEmailChange>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { repo.changes.collect { changes += it } }
        val ids = repo.getMaskedEmails().getOrThrow().take(2).map { it.id }

        repo.updateMaskedEmails(
            ids.associateWith { UpdateMaskedEmailParams(state = EmailState.DISABLED) },
        ).getOrThrow()

        assertEquals(1, changes.size)
        val batch = changes.single() as MaskedEmailChange.BatchUpserted
        assertEquals(ids.toSet(), batch.masks.map { it.id }.toSet())
        assertTrue(batch.masks.all { it.state == EmailState.DISABLED })
    }
}
