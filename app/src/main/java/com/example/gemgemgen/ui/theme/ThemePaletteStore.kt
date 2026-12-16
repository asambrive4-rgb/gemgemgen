// 역할: Jetpack DataStore에 저장된 테마 색상 및 모드를 앱 시작 시 원자적으로 불러오고, OS 앱별 야간 모드(UiModeManager)와 동기화합니다.
package com.example.gemgemgen.ui.theme

import android.app.UiModeManager
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.gemgemgen.core.android.safeData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

private val Context.themeDataStore: DataStore<Preferences> by preferencesDataStore(
    name = ThemePaletteStore.DATASTORE_NAME
)

data class AppThemeConfig(
    val palette: AppThemePalette = AppThemePalette.DEFAULT,
    val mode: AppThemeMode = AppThemeMode.DEFAULT
)

internal fun AppThemeMode.toSystemNightMode(): Int = when (this) {
    AppThemeMode.SYSTEM -> UiModeManager.MODE_NIGHT_AUTO
    AppThemeMode.LIGHT -> UiModeManager.MODE_NIGHT_NO
    AppThemeMode.DARK -> UiModeManager.MODE_NIGHT_YES
}

class ThemePaletteStore(
    private val dataStore: DataStore<Preferences>,
    coroutineScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    sharingStarted: SharingStarted = SharingStarted.Eagerly,
    private val applyApplicationNightMode: (AppThemeMode) -> Unit = {}
) {
    constructor(
        context: Context,
        coroutineScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        sharingStarted: SharingStarted = SharingStarted.Eagerly
    ) : this(
        dataStore = context.applicationContext.themeDataStore,
        coroutineScope = coroutineScope,
        sharingStarted = sharingStarted,
        applyApplicationNightMode = createSystemNightModeApplier(context.applicationContext)
    )

    private val scope = coroutineScope
    private val nightModeLock = Any()

    @Volatile
    private var lastAppliedMode: AppThemeMode? = null

    val themeConfigFlow: Flow<AppThemeConfig> = dataStore.safeData
        .map { preferences ->
            val palette = AppThemePalette.fromId(preferences[KEY_THEME_PALETTE])
            val mode = AppThemeMode.fromId(preferences[KEY_THEME_MODE])
            AppThemeConfig(palette = palette, mode = mode)
        }
        .distinctUntilChanged()

    val paletteFlow: Flow<AppThemePalette> = themeConfigFlow
        .map { it.palette }
        .distinctUntilChanged()

    val modeFlow: Flow<AppThemeMode> = themeConfigFlow
        .map { it.mode }
        .distinctUntilChanged()

    val loadedThemeConfig: StateFlow<AppThemeConfig?> = themeConfigFlow
        .onEach { config -> syncApplicationNightMode(config.mode) }
        .stateIn(
            scope = scope,
            started = sharingStarted,
            initialValue = null
        )

    val currentPalette: StateFlow<AppThemePalette> = loadedThemeConfig
        .map { it?.palette ?: AppThemePalette.DEFAULT }
        .stateIn(
            scope = scope,
            started = sharingStarted,
            initialValue = AppThemePalette.DEFAULT
        )

    val currentMode: StateFlow<AppThemeMode> = loadedThemeConfig
        .map { it?.mode ?: AppThemeMode.DEFAULT }
        .stateIn(
            scope = scope,
            started = sharingStarted,
            initialValue = AppThemeMode.DEFAULT
        )

    fun loadPalette(): AppThemePalette = loadedThemeConfig.value?.palette ?: AppThemePalette.DEFAULT

    fun loadMode(): AppThemeMode = loadedThemeConfig.value?.mode ?: AppThemeMode.DEFAULT

    fun setPalette(palette: AppThemePalette) {
        scope.launch {
            dataStore.edit { preferences ->
                preferences[KEY_THEME_PALETTE] = palette.id
            }
        }
    }

    fun setThemeMode(mode: AppThemeMode) {
        syncApplicationNightMode(mode)
        scope.launch {
            dataStore.edit { preferences ->
                preferences[KEY_THEME_MODE] = mode.id
            }
        }
    }

    private fun syncApplicationNightMode(mode: AppThemeMode) {
        val shouldApply = synchronized(nightModeLock) {
            if (lastAppliedMode == mode) {
                false
            } else {
                lastAppliedMode = mode
                true
            }
        }
        if (shouldApply) {
            applyApplicationNightMode(mode)
        }
    }

    companion object {
        const val DATASTORE_NAME = "theme_preferences"
        val KEY_THEME_PALETTE = stringPreferencesKey("selected_theme_palette")
        val KEY_THEME_MODE = stringPreferencesKey("selected_theme_mode")

        private fun createSystemNightModeApplier(appContext: Context): (AppThemeMode) -> Unit = { mode ->
            appContext.getSystemService(UiModeManager::class.java)
                ?.setApplicationNightMode(mode.toSystemNightMode())
        }
    }
}
