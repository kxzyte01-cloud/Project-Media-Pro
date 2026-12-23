package com.projectmediapro.app.navigation

import android.net.Uri


import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.projectmediapro.core.designsystem.theme.MediaProTransitions
import com.projectmediapro.app.BuildConfig
import com.projectmediapro.app.di.AppContainer
import com.projectmediapro.app.editor.EditorScreen
import com.projectmediapro.app.editor.EditorViewModel
import com.projectmediapro.app.home.HomeEffect
import com.projectmediapro.app.home.HomeScreen
import com.projectmediapro.app.home.HomeViewModel
import com.projectmediapro.app.qa.QaLabDemoProjectBuilder
import com.projectmediapro.app.qa.QaLabScreen
import com.projectmediapro.app.qa.QaLabSuiteRunner
import com.projectmediapro.app.settings.SettingsEvent
import com.projectmediapro.app.settings.SettingsScreen
import com.projectmediapro.app.settings.SettingsViewModel
import com.projectmediapro.app.template.TemplateBuilderScreen
import com.projectmediapro.app.template.TemplateBuilderViewModel
import com.projectmediapro.app.template.TemplatesEffect
import com.projectmediapro.app.template.TemplatesScreen
import com.projectmediapro.app.template.TemplatesViewModel
import com.projectmediapro.app.template.UseTemplateEffect
import com.projectmediapro.app.template.UseTemplateScreen
import com.projectmediapro.app.template.UseTemplateViewModel


object AppRoutes {
    const val HOME = "home"
    const val SETTINGS = "settings"
    const val QA_LAB = "qa_lab"
    const val TEMPLATES = "templates"
    const val PROJECT_ID_ARG = "projectId"
    const val EDITOR = "editor/{$PROJECT_ID_ARG}"
    const val TEMPLATE_ID_ARG = "templateId"
    const val TEMPLATE_BUILDER = "template/{$TEMPLATE_ID_ARG}"
    const val USE_TEMPLATE = "use_template/{$TEMPLATE_ID_ARG}"


    fun editorRoute(projectId: String): String = "editor/$projectId"
    fun templateBuilderRoute(templateId: String): String = "template/$templateId"
    fun useTemplateRoute(templateId: String): String = "use_template/$templateId"
}


@Composable
fun AppNavHost(
    container: AppContainer,
    modifier: Modifier = Modifier,
    navController: NavHostController = rememberNavController(),
) {
    NavHost(
        navController = navController,
        startDestination = AppRoutes.HOME,
        modifier = modifier,
        enterTransition = { MediaProTransitions.screenEnter },
        exitTransition = { MediaProTransitions.screenExit },
        popEnterTransition = { MediaProTransitions.screenPopEnter },
        popExitTransition = { MediaProTransitions.screenPopExit },
    ) {
        composable(route = AppRoutes.HOME) {
            val viewModel: HomeViewModel = viewModel(
                factory = HomeViewModel.provideFactory(
                    projectRepository = container.projectRepository,
                ),
            )
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()
            LaunchedEffect(viewModel) {
                viewModel.effects.collect { effect ->
                    when (effect) {
                        is HomeEffect.OpenProject -> {
                            navController.navigate(AppRoutes.editorRoute(effect.projectId)) {
                                launchSingleTop = true
                            }
                        }
                    }
                }
            }
            LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refresh() }
            HomeScreen(
                uiState = uiState,
                onEvent = viewModel::onEvent,
                onOpenProject = { projectId ->
                    navController.navigate(AppRoutes.editorRoute(projectId)) {
                        launchSingleTop = true
                    }
                },
                onOpenTemplates = {
                    navController.navigate(AppRoutes.TEMPLATES) {
                        launchSingleTop = true
                    }
                },
                onOpenSettings = {
                    navController.navigate(AppRoutes.SETTINGS) {
                        launchSingleTop = true
                    }
                },
            )
        }


        composable(route = AppRoutes.TEMPLATES) {
            val appContext = LocalContext.current.applicationContext
            val viewModel: TemplatesViewModel = viewModel(
                factory = TemplatesViewModel.provideFactory(
                    templateRepository = container.templateRepository,
                    templateMediaStorage = container.templateMediaStorage,
                    openInputStream = { uri -> appContext.contentResolver.openInputStream(Uri.parse(uri)) },
                    openOutputStream = { uri -> appContext.contentResolver.openOutputStream(Uri.parse(uri), "wt") },
                ),
            )
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()
            LaunchedEffect(viewModel) {
                viewModel.effects.collect { effect ->
                    when (effect) {
                        is TemplatesEffect.OpenTemplate -> {
                            navController.navigate(AppRoutes.templateBuilderRoute(effect.templateId)) {
                                launchSingleTop = true
                            }
                        }
                    }
                }
            }
            TemplatesScreen(
                uiState = uiState,
                onEvent = viewModel::onEvent,
                onOpenTemplate = { templateId ->
                    navController.navigate(AppRoutes.templateBuilderRoute(templateId)) {
                        launchSingleTop = true
                    }
                },
                onUseTemplate = { templateId ->
                    navController.navigate(AppRoutes.useTemplateRoute(templateId)) {
                        launchSingleTop = true
                    }
                },
                onNavigateBack = {
                    if (navController.previousBackStackEntry != null) navController.popBackStack()
                },
            )
        }


        composable(
            route = AppRoutes.TEMPLATE_BUILDER,
            arguments = listOf(
                navArgument(AppRoutes.TEMPLATE_ID_ARG) { type = NavType.StringType },
            ),
        ) { backStackEntry ->
            val templateId = backStackEntry.arguments?.getString(AppRoutes.TEMPLATE_ID_ARG).orEmpty()
            val viewModel: TemplateBuilderViewModel = viewModel(
                factory = TemplateBuilderViewModel.provideFactory(
                    templateId = templateId,
                    repository = container.templateRepository,
                ),
            )
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()
            TemplateBuilderScreen(
                uiState = uiState,
                onEvent = viewModel::onEvent,
                onNavigateBack = {
                    if (navController.previousBackStackEntry != null) navController.popBackStack()
                },
            )
        }


        composable(
            route = AppRoutes.USE_TEMPLATE,
            arguments = listOf(
                navArgument(AppRoutes.TEMPLATE_ID_ARG) { type = NavType.StringType },
            ),
        ) { backStackEntry ->
            val templateId = backStackEntry.arguments?.getString(AppRoutes.TEMPLATE_ID_ARG).orEmpty()
            val viewModel: UseTemplateViewModel = viewModel(
                factory = UseTemplateViewModel.provideFactory(
                    templateId = templateId,
                    templateRepository = container.templateRepository,
                    projectCreator = container.templateProjectCreator,
                ),
            )
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()
            LaunchedEffect(viewModel) {
                viewModel.effects.collect { effect ->
                    when (effect) {
                        is UseTemplateEffect.OpenProject -> {
                            navController.navigate(AppRoutes.editorRoute(effect.projectId)) {
                                popUpTo(AppRoutes.TEMPLATES)
                                launchSingleTop = true
                            }
                        }
                    }
                }
            }
            UseTemplateScreen(
                uiState = uiState,
                onEvent = viewModel::onEvent,
                onNavigateBack = {
                    if (navController.previousBackStackEntry != null) navController.popBackStack()
                },
            )
        }


        composable(
            route = AppRoutes.EDITOR,
            arguments = listOf(
                navArgument(AppRoutes.PROJECT_ID_ARG) { type = NavType.StringType },
            ),
        ) { backStackEntry ->
            val projectId = backStackEntry.arguments?.getString(AppRoutes.PROJECT_ID_ARG).orEmpty()
            val viewModel: EditorViewModel = viewModel(
                factory = EditorViewModel.provideFactory(
                    projectId = projectId,
                    repository = container.projectRepository,
                    videoImporter = container.videoImporter,
                    mediaStorage = container.mediaStorage,
                    audioImporter = container.audioImporter,
                    overlayImporter = container.overlayImporter,
                    videoExporter = container.videoExporter,
                    exportSaver = container.exportSaver,
                    cacheSpaceProvider = container.cacheSpaceProvider,
                    tempDirectory = container.exportTempDirectory,
                    captionRepository = container.captionRepository,
                    pcmAudioExtractor = container.pcmAudioExtractor,
                    transcriptionEngine = container.transcriptionEngine,
                    freezeFrameExtractor = container.freezeFrameExtractor,
                    videoAudioExtractor = container.videoAudioExtractor,
                    frameSnapshotSaver = container.frameSnapshotSaver,
                    projectTemplateSaver = container.projectTemplateSaver,
                    templateRepository = container.templateRepository,
                    customFontStorage = container.customFontStorage,
                    motionLyricPackStorage = container.motionLyricPackStorage,
                    registerCacheTrimmer = container::registerCacheTrimmer,
                    newVoiceoverRecorder = container::newVoiceoverRecorder,
                    onnxModelManager = container.onnxModelManager,
                    lyricsEngine = container.lyricsIsolationAndAlignEngine,
                    exportForegroundController = container.exportForegroundController,
                    aiIntraOpThreads = container.aiIntraOpThreads,
                ),
            )
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()
            EditorScreen(
                uiState = uiState,
                onEvent = viewModel::onEvent,
                mediaStorage = container.mediaStorage,
                onNavigateBack = {
                    if (navController.previousBackStackEntry != null) navController.popBackStack()
                },
                playback = viewModel.playback,
                effects = viewModel.effects,
                attachPlaybackEngine = viewModel::attachPlaybackEngine,
                registerCacheTrimmer = container::registerCacheTrimmer,
                customFontStorage = container.customFontStorage,
                motionLyricPackStorage = container.motionLyricPackStorage,
                projectTemplateSaver = container.projectTemplateSaver,
                newVoiceoverRecorder = container::newVoiceoverRecorder,
                onClearError = viewModel::clearError,
            )
        }


        composable(route = AppRoutes.SETTINGS) {
            val viewModel: SettingsViewModel = viewModel(
                factory = SettingsViewModel.provideFactory(
                    themePreferencesStore = container.themePreferencesStore,
                    privacyPolicyDataSource = container.privacyPolicyDataSource,
                    appVersionName = container.appVersionName,
                    storageInspector = container.storageInspector,
                    onnxModelManager = container.onnxModelManager,
                ),
            )
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()
            LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
                viewModel.onEvent(SettingsEvent.RefreshStorage)
            }
            SettingsScreen(
                uiState = uiState,
                onEvent = viewModel::onEvent,
                onNavigateBack = {
                    if (navController.previousBackStackEntry != null) navController.popBackStack()
                },
                onOpenQaLab = if (BuildConfig.DEBUG) {
                    {
                        navController.navigate(AppRoutes.QA_LAB) {
                            launchSingleTop = true
                        }
                    }
                } else {
                    null
                },
            )
        }


        if (BuildConfig.DEBUG) {
            composable(route = AppRoutes.QA_LAB) {
                val context = LocalContext.current
                QaLabScreen(
                    appVersionName = container.appVersionName,
                    onCreateDemoProject = { templateId, transparentBg, fontScale ->
                        QaLabDemoProjectBuilder.buildAndSave(
                            projectRepository = container.projectRepository,
                            captionRepository = container.captionRepository,
                            mediaStorage = container.mediaStorage,
                            templateId = templateId,
                            transparentBackground = transparentBg,
                            fontScale = fontScale,
                        )
                    },
                    onRunAllProbes = { onProgress ->
                        QaLabSuiteRunner.runAllProbes(
                            context = context,
                            container = container,
                            onProbeProgress = onProgress,
                        )
                    },
                    onRunExportSmokeTest = {
                        QaLabSuiteRunner.runExportSmokeTest(
                            context = context,
                            container = container,
                        )
                    },
                    onCreateStressProject = { preset ->
                        QaLabDemoProjectBuilder.buildStressProject(
                            projectRepository = container.projectRepository,
                            captionRepository = container.captionRepository,
                            mediaStorage = container.mediaStorage,
                            preset = preset,
                        )
                    },
                    onOpenEditor = { projectId ->
                        navController.navigate(AppRoutes.editorRoute(projectId)) {
                            launchSingleTop = true
                        }
                    },
                    onNavigateBack = {
                        if (navController.previousBackStackEntry != null) navController.popBackStack()
                    },
                )
            }
        }
    }
}
