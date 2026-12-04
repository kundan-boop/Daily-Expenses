package com.example

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.example.data.DatabaseSafetyManager
import com.example.data.DbStartupState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import com.example.ui.AuthViewModel
import com.example.ui.screens.DatabaseRecoveryScreen
import com.example.ui.screens.MainContainer
import com.example.ui.theme.DailyExpenseTheme
import com.example.utils.AppPreferencesManager
import com.example.utils.BackupManager
import com.example.utils.ThemeMode

class MainActivity : FragmentActivity() {

    private val authViewModel: AuthViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Auto re-lock app (respecting SecurityVault timeout) and trigger backup whenever backgrounded
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                authViewModel.onAppForegrounded()
            }

            override fun onStop(owner: LifecycleOwner) {
                authViewModel.onAppBackgrounded()
                BackupManager.performAutoBackupOnAppClose(applicationContext)
            }
        })

        enableEdgeToEdge()
        setContent {
            val themeMode by AppPreferencesManager.themeModeFlow.collectAsStateWithLifecycle()
            val dbStartupState by DatabaseSafetyManager.startupState.collectAsStateWithLifecycle()
            val hideRecentsPreview by com.example.security.SecurityVault.hideRecentsPreviewFlow.collectAsStateWithLifecycle()
            val blockScreenshots by com.example.security.SecurityVault.blockScreenshotsFlow.collectAsStateWithLifecycle()
            val systemDark = isSystemInDarkTheme()
            val useDarkTheme = when (themeMode) {
                ThemeMode.SYSTEM -> systemDark
                ThemeMode.DARK -> true
                ThemeMode.LIGHT -> false
            }

            val trustGateVisible by authViewModel.trustGateVisible.collectAsStateWithLifecycle()
            val trustRemainingSeconds by authViewModel.trustRemainingSeconds.collectAsStateWithLifecycle()

            LaunchedEffect(Unit) {
                DatabaseSafetyManager.ensurePreparedAndVerified(applicationContext)
            }

            val view = LocalView.current
            if (!view.isInEditMode) {
                SideEffect {
                    val controller = WindowCompat.getInsetsController(window, view)
                    controller.isAppearanceLightStatusBars = false
                    controller.isAppearanceLightNavigationBars = !useDarkTheme

                    val secureFlagRequired = blockScreenshots ||
                        (hideRecentsPreview && android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU)
                    if (secureFlagRequired) {
                        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
                    } else {
                        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
                    }
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                        setRecentsScreenshotEnabled(!hideRecentsPreview && !blockScreenshots)
                    }
                }
            }
            DailyExpenseTheme(darkTheme = useDarkTheme) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    if (trustGateVisible) {
                        com.example.ui.screens.security.StartupTrustScreen(
                            authViewModel = authViewModel,
                            remainingSeconds = trustRemainingSeconds,
                            onTapToContinue = { authViewModel.skipTrustGate() }
                        )
                    } else {
                        when (val state = dbStartupState) {
                            is DbStartupState.Checking -> {
                                Box(
                                    modifier = Modifier.fillMaxSize(),
                                    contentAlignment = Alignment.Center
                                ) {
                                    CircularProgressIndicator()
                                }
                            }

                            is DbStartupState.MigrationFailed -> {
                                DatabaseRecoveryScreen(
                                    state = state,
                                    onRetry = {},
                                    onRestoreCompleted = {
                                        lifecycleScope.launch(Dispatchers.IO) {
                                            MainApplication.initializeDatabaseReadyServices(applicationContext)
                                        }
                                    }
                                )
                            }

                            is DbStartupState.Ready -> {
                                MainContainer(authViewModel = authViewModel)
                            }
                        }
                    }
                }
            }
        }
    }
}
