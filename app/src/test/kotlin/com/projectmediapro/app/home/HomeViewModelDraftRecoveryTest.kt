package com.projectmediapro.app.home

import com.projectmediapro.app.data.media.ProjectMediaStorage
import com.projectmediapro.app.data.project.FileProjectRepository
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModelDraftRecoveryTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun init_surfacesRecoverableDrafts_andRecoverCommitsClearsAndOpens() = runTest(testDispatcher) {
        val now = AtomicLong(1_000L)
        val projectsDir = folder.newFolder("projects")
        val mediaStorage = ProjectMediaStorage(folder.newFolder("media"))
        val repository = FileProjectRepository(
            directory = projectsDir,
            ioDispatcher = testDispatcher,
            clock = { now.get() },
            mediaStorage = mediaStorage,
        )

        val committed = repository.createProject("Original Title")
        now.set(2_000L)
        val draft = committed.copy(title = "Recovered Cut")
        repository.saveDraft(draft)

        val viewModel = HomeViewModel(
            projectRepository = repository,
            mediaStorage = mediaStorage,
            ioDispatcher = testDispatcher,
        )
        advanceUntilIdle()

        assertEquals(1, viewModel.uiState.value.recoverableDrafts.size)
        assertEquals("Recovered Cut", viewModel.uiState.value.recoverableDrafts.first().title)

        viewModel.onEvent(HomeEvent.RecoverDraft(viewModel.uiState.value.recoverableDrafts.first()))
        advanceUntilIdle()

        val effect = viewModel.effects.first()
        assertEquals(HomeEffect.OpenProject(committed.id), effect)
        assertTrue(viewModel.uiState.value.recoverableDrafts.isEmpty())
        assertEquals("Recovered Cut", repository.getProject(committed.id)?.title)
        assertTrue(repository.listRecoverableDrafts().isEmpty())
    }

    @Test
    fun discardDraft_removesDraftWithoutModifyingCommittedProject() = runTest(testDispatcher) {
        val now = AtomicLong(1_000L)
        val projectsDir = folder.newFolder("projects")
        val mediaStorage = ProjectMediaStorage(folder.newFolder("media"))
        val repository = FileProjectRepository(
            directory = projectsDir,
            ioDispatcher = testDispatcher,
            clock = { now.get() },
            mediaStorage = mediaStorage,
        )

        val committed = repository.createProject("Committed Cut")
        now.set(2_000L)
        repository.saveDraft(committed.copy(title = "Abandoned Draft"))

        val viewModel = HomeViewModel(
            projectRepository = repository,
            mediaStorage = mediaStorage,
            ioDispatcher = testDispatcher,
        )
        advanceUntilIdle()
        assertEquals(1, viewModel.uiState.value.recoverableDrafts.size)

        viewModel.onEvent(HomeEvent.DiscardDraft(committed.id))
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.recoverableDrafts.isEmpty())
        assertEquals("Committed Cut", repository.getProject(committed.id)?.title)
        assertTrue(repository.listRecoverableDrafts().isEmpty())
    }
}
