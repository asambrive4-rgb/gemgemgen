// 역할: 앱의 기본 안드로이드 액티비티로 저장된 테마가 로드될 때까지 첫 프레임 그리기를 보류하여 시작 시 라이트 모드 깜빡임을 방지하고 Edge-to-Edge 컴포즈 UI를 표시합니다.
package com.example.gemgemgen.ui

import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.View
import android.view.ViewTreeObserver
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.gemgemgen.GemgemgenApplication
import com.example.gemgemgen.ui.android.AndroidAutomationHost
import com.example.gemgemgen.ui.theme.GemgemgenTheme
import com.example.gemgemgen.ui.theme.toAppColors

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val appContainer = (application as GemgemgenApplication).appContainer
        val initialSystemDark =
            (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        val preloadedConfig = appContainer.themePaletteStore.loadedThemeConfig.value
        val initialIsDark = preloadedConfig?.mode?.isDark(initialSystemDark) ?: initialSystemDark
        applySystemBarsAndWindowBackground(
            isDark = initialIsDark,
            canvasArgb = preloadedConfig?.palette?.toAppColors(isDark = initialIsDark)?.canvas?.toArgb()
        )

        var isThemeReadyToDraw = false
        val contentView = findViewById<View>(android.R.id.content)
        contentView.viewTreeObserver.addOnPreDrawListener(
            object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    if (!isThemeReadyToDraw) return false
                    contentView.viewTreeObserver.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
                    return true
                }
            }
        )

        setContent {
            val loadedTheme by appContainer.themePaletteStore.loadedThemeConfig.collectAsStateWithLifecycle()
            val themeConfig = loadedTheme ?: return@setContent
            val isDark = themeConfig.mode.isDark(isSystemInDarkTheme())
            val canvasArgb = themeConfig.palette.toAppColors(isDark = isDark).canvas.toArgb()

            DisposableEffect(isDark, canvasArgb) {
                applySystemBarsAndWindowBackground(isDark = isDark, canvasArgb = canvasArgb)
                onDispose {}
            }
            SideEffect {
                isThemeReadyToDraw = true
            }

            GemgemgenTheme(palette = themeConfig.palette, themeMode = themeConfig.mode) {
                AndroidAutomationHost(appContainer)
            }
        }
    }

    private fun applySystemBarsAndWindowBackground(isDark: Boolean, canvasArgb: Int?) {
        enableEdgeToEdge(
            statusBarStyle = if (isDark) {
                SystemBarStyle.dark(Color.TRANSPARENT)
            } else {
                SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
            },
            navigationBarStyle = if (isDark) {
                SystemBarStyle.dark(Color.TRANSPARENT)
            } else {
                SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
            }
        )
        if (canvasArgb != null) {
            window.setBackgroundDrawable(ColorDrawable(canvasArgb))
        }
    }
}
