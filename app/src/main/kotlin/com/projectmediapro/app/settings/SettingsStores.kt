package com.projectmediapro.app.settings

import android.annotation.SuppressLint
import android.content.Context
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** Matches MainActivity.kt contract (`ThemePreference.SYSTEM / LIGHT / DARK`). */
enum class ThemePreference(val label: String) {
    DARK("OLED Dark"),
    SYSTEM("System"),
    LIGHT("Light"),
}

interface ThemePreferencesStore {
    val themePreference: StateFlow<ThemePreference>
    suspend fun setThemePreference(preference: ThemePreference)
}

/**
 * Zero-main-thread-disk-I/O theme store: constructor only stores appContext and loads the
 * saved preference asynchronously on [ioDispatcher] (preserving AppContainer's startup contract).
 */
class DataStoreThemePreferencesStore(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ThemePreferencesStore {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val _themePreference = MutableStateFlow(ThemePreference.DARK)
    override val themePreference: StateFlow<ThemePreference> = _themePreference.asStateFlow()
    private val userOverrodePreference = AtomicBoolean(false)

    init {
        scope.launch {
            val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val raw = prefs.getString(KEY_THEME_PREF, ThemePreference.DARK.name)
            val parsed = ThemePreference.entries.firstOrNull { it.name == raw } ?: ThemePreference.DARK
            if (!userOverrodePreference.get()) {
                _themePreference.value = parsed
            }
        }
    }

    override suspend fun setThemePreference(preference: ThemePreference) {
        userOverrodePreference.set(true)
        _themePreference.value = preference
        withContext(ioDispatcher) {
            appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_THEME_PREF, preference.name)
                .apply()
        }
    }

    private companion object {
        const val PREFS_NAME = "project_media_pro_theme"
        const val KEY_THEME_PREF = "theme_preference"
    }
}

interface PrivacyPolicyDataSource {
    suspend fun loadPolicyText(): String
}

/** Reads `res/raw/privacy_policy` when bundled, or returns the verified offline privacy guarantee. */
class RawResourcePrivacyPolicyDataSource(
    private val context: Context,
) : PrivacyPolicyDataSource {

    @SuppressLint("DiscouragedApi")
    override suspend fun loadPolicyText(): String {
        val resId = context.resources.getIdentifier("privacy_policy", "raw", context.packageName)
        if (resId != 0) {
            val loaded = runCatching {
                context.resources.openRawResource(resId).bufferedReader().use { it.readText() }
            }.getOrNull()
            if (!loaded.isNullOrBlank()) return loaded
        }
        return DEFAULT_OFFLINE_POLICY
    }

    private companion object {
        const val DEFAULT_OFFLINE_POLICY =
            "Project Media Pro is 100% offline-first.\n\n" +
                "• Zero analytics, telemetry, ads, or cloud uploads.\n" +
                "• All video editing, audio DSP, shaders, beat detection, and exports run locally on your device.\n" +
                "• The only optional network requests are user-initiated HTTPS downloads of open-source offline models " +
                "in Settings (sherpa-onnx Lyrics AI models from github.com), " +
                "which you can delete anytime.\n" +
                "• Optional English Lyrics model uses NVIDIA Parakeet TDT 0.6B v2 (CC-BY-4.0, NVIDIA Corporation) " +
                "exported via sherpa-onnx (Apache-2.0)."
    }
}

data class StorageBreakdown(
    val projectsAndMediaBytes: Long = 0L,
    val offlineModelsBytes: Long = 0L,
    val exportCacheBytes: Long = 0L,
) {
    val totalBytes: Long get() = projectsAndMediaBytes + offlineModelsBytes + exportCacheBytes
}

/** Inspects local private storage usage and clears temporary export cache files. */
class AppStorageInspector(
    private val projectsMediaDirs: List<File>,
    private val modelDirs: List<File>,
    private val exportCacheDir: File,
) {
    fun inspect(): StorageBreakdown = StorageBreakdown(
        projectsAndMediaBytes = projectsMediaDirs.sumOf { directoryBytes(it) },
        offlineModelsBytes = modelDirs.sumOf { directoryBytes(it) },
        exportCacheBytes = directoryBytes(exportCacheDir),
    )

    fun clearExportCache(): Long {
        if (!exportCacheDir.exists()) return 0L
        val before = directoryBytes(exportCacheDir)
        exportCacheDir.listFiles()?.forEach { child ->
            runCatching { child.deleteRecursively() }
        }
        val after = directoryBytes(exportCacheDir)
        return (before - after).coerceAtLeast(0L)
    }

    private fun directoryBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        var total = 0L
        dir.walkTopDown().forEach { file ->
            if (file.isFile) total += file.length().coerceAtLeast(0L)
        }
        return total
    }
}
