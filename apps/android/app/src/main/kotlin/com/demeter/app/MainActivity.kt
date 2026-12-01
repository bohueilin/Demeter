package com.demeter.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.IntentCompat
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.launch
import com.demeter.app.platform.capture.CapturePass
import com.demeter.app.ui.DemeterNavHost
import com.demeter.app.ui.DemeterViewModel
import com.demeter.app.ui.theme.DemeterTheme

class MainActivity : ComponentActivity() {

    companion object {
        /** A screen to open from a notification; only known values are honoured. */
        const val EXTRA_DESTINATION = "destination"
        private val DESTINATIONS = setOf("review", "capture")
    }

    private val viewModel: DemeterViewModel by viewModels()

    private val pendingDestination = mutableStateOf<String?>(null)

    private fun extractDestination(intent: Intent?): String? =
        intent?.getStringExtra(EXTRA_DESTINATION)?.takeIf { it in DESTINATIONS }

    /** Set from notification taps; validated because the extra is attacker-controllable. */
    private val pendingAccountId = mutableStateOf<String?>(null)

    private val uuidRegex =
        Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

    private fun extractAccountId(intent: Intent?): String? =
        intent?.getStringExtra("accountId")?.takeIf { uuidRegex.matches(it) }

    /** A screenshot shared into Demeter via ACTION_SEND, for on-device OCR import. */
    private val sharedImage = mutableStateOf<Uri?>(null)

    private fun extractSharedImage(intent: Intent?): Uri? {
        if (intent?.action != Intent.ACTION_SEND) return null
        if (intent.type?.startsWith("image/") != true) return null
        return IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Long screenshots ("Capture more") of Demeter can crash the app: the framework's
        // scroll-capture connection may run its start callback after it was closed (NPE in
        // ScrollCaptureConnection, reproduced under a monkey run). Ordinary screenshots are
        // unaffected; only the scrolling capture of Demeter's own screens is turned off.
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            window.decorView.scrollCaptureHint = android.view.View.SCROLL_CAPTURE_HINT_EXCLUDE_DESCENDANTS
        }
        pendingAccountId.value = extractAccountId(intent)
        pendingDestination.value = extractDestination(intent)
        sharedImage.value = extractSharedImage(intent)
        setContent {
            DemeterTheme {
                val navController = rememberNavController()
                DemeterNavHost(navController = navController, viewModel = viewModel)
                // Privacy mode: FLAG_SECURE blocks screenshots/screen recording and
                // redacts the app in the recents switcher. Applied reactively.
                val secure = viewModel.privacySecure.value
                LaunchedEffect(secure) {
                    if (secure) {
                        window.setFlags(
                            android.view.WindowManager.LayoutParams.FLAG_SECURE,
                            android.view.WindowManager.LayoutParams.FLAG_SECURE,
                        )
                    } else {
                        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
                    }
                }
                val target = pendingAccountId.value
                LaunchedEffect(target) {
                    if (target != null && viewModel.onboarded) {
                        pendingAccountId.value = null
                        runCatching { navController.navigate("account/$target") }
                    }
                }
                val destination = pendingDestination.value
                LaunchedEffect(destination) {
                    if (destination != null && viewModel.onboarded) {
                        pendingDestination.value = null
                        runCatching { navController.navigate(destination) { launchSingleTop = true } }
                    }
                }
                val shared = sharedImage.value
                LaunchedEffect(shared) {
                    if (shared != null) {
                        sharedImage.value = null
                        // Navigate first so the share gets immediate feedback; the Import
                        // screen shows "Reading screenshot on-device…" until OCR finishes.
                        // Clear any previously staged text so this share never seeds stale,
                        // and reuse an existing Import entry instead of stacking a second.
                        viewModel.clearPendingImport()
                        runCatching { navController.navigate("import") { launchSingleTop = true } }
                        viewModel.ingestSharedImage(shared) {}
                    }
                }
            }
        }
    }

    // singleTask: a notification tap while the app is running lands here, not onCreate.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        pendingAccountId.value = extractAccountId(intent)
        pendingDestination.value = extractDestination(intent)
        extractSharedImage(intent)?.let { sharedImage.value = it }
    }

    override fun onStart() {
        super.onStart()
        // Opening Demeter is the freshest moment to look for new screenshots and roll
        // projected cycles forward; the background job covers the rest of the time.
        val app = application as DemeterApp
        app.appScope.launch { CapturePass.run(app, "app_open") }
    }
}
