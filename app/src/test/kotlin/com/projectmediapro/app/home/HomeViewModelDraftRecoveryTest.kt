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
import org.junit.Assert.assertNull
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
    fun createAndRenameProject_updatesListAndEmitsOpenEffect() = runTest(testDispatcher) {
        val now = AtomicLong(1_000L)
        val projectsDir = folder.newFolder("projects")
        val mediaStorage = ProjectMediaStorage(folder.newFolder("media"))
        val repository = FileProjectRepository(
            directory = projectsDir,
            ioDispatcher = testDispatcher,
            clock = { now.incrementAndGet() },
            mediaStorage = mediaStorage,
        )

        val viewModel = HomeViewModel(
            projectRepository = repository,
            mediaStorage = mediaStorage,
            ioDispatcher = testDispatcher,
        )
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.projects.isEmpty())

        viewModel.onEvent(HomeEvent.CreateProject("First Cut"))
        advanceUntilIdle()

        val created = viewModel.uiState.value.projects.single()
        assertEquals("First Cut", created.title)
        assertEquals(HomeEffect.OpenProject(created.id), viewModel.effects.first())

        viewModel.onEvent(HomeEvent.RenameProject(created.id, "Final Cut"))
        advanceUntilIdle()

        assertEquals("Final Cut", viewModel.uiState.value.projects.single().title)
        assertEquals("Final Cut", repository.getProject(created.id)?.title)
    }

    @Test
    fun deleteProject_removesCommittedProjectFromStateAndDisk() = runTest(testDispatcher) {
        val now = AtomicLong(1_000L)
        val projectsDir = folder.newFolder("projects-del")
        val mediaStorage = ProjectMediaStorage(folder.newFolder("media-del"))
        val repository = FileProjectRepository(
            directory = projectsDir,
            ioDispatcher = testDispatcher,
            clock = { now.incrementAndGet() },
            mediaStorage = mediaStorage,
        )

        val committed = repository.createProject("To Delete")
        val viewModel = HomeViewModel(
            projectRepository = repository,
            mediaStorage = mediaStorage,
            ioDispatcher = testDispatcher,
        )
        advanceUntilIdle()
        assertEquals(1, viewModel.uiState.value.projects.size)

        viewModel.onEvent(HomeEvent.DeleteProject(committed.id))
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.projects.isEmpty())
        assertNull(repository.getProject(committed.id))
    }
}
