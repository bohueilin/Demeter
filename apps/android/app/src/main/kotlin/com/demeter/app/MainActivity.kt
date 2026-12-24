package com.demeter.app

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.IntentCompat
import androidx.navigation.compose.rememberNavController
import com.demeter.app.platform.capture.CapturePass
import com.demeter.app.ui.DemeterNavHost
import com.demeter.app.ui.DemeterViewModel
import com.demeter.app.ui.goToToday
import com.demeter.app.ui.theme.DemeterTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    companion object {
        /** A page to open from a notification. */
        const val EXTRA_DESTINATION = "destination"
        private val DESTINATIONS = setOf("review", "capture")
        private val ACCOUNT_ID = Regex("^[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}$")
    }

    private val viewModel: DemeterViewModel by viewModels()

    /** The page a notification asks for, and the pictures another app shared, until the UI takes them. */
    private val askedPage = mutableStateOf<String?>(null)
    private val sharedPictures = mutableStateOf<List<Uri>>(emptyList())

    /** Any app can send these extras, so only the known pages and a well-formed account id count. */
    private fun read(intent: Intent) {
        askedPage.value = intent.getStringExtra("accountId")?.takeIf(ACCOUNT_ID::matches)?.let { "tool/$it" }
            ?: intent.getStringExtra(EXTRA_DESTINATION)?.takeIf { it in DESTINATIONS }
        // Whatever the type says: a gallery shares pictures and videos together as "*/*".
        sharedPictures.value = when (intent.action) {
            Intent.ACTION_SEND ->
                listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE ->
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> emptyList()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Android's scrolling screenshot ("Capture more") can crash the app it captures, so it is
        // off for Demeter's own pages. Ordinary screenshots are unaffected.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            window.decorView.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_EXCLUDE_DESCENDANTS
        }
        // Not again when Android restores the page or reopens it from Recents: that share is done.
        val reopened = savedInstanceState != null || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (!reopened) read(intent)
        setContent {
            DemeterTheme {
                val nav = rememberNavController()
                DemeterNavHost(nav, viewModel)

                // Also blocks screenshots and screen recording of Demeter.
                val hidden = viewModel.privacySecure.value
                LaunchedEffect(hidden) {
                    window.setFlags(if (hidden) WindowManager.LayoutParams.FLAG_SECURE else 0, WindowManager.LayoutParams.FLAG_SECURE)
                }
                val page = askedPage.value
                LaunchedEffect(page) {
                    if (page != null && viewModel.onboarded) {
                        askedPage.value = null
                        nav.navigate(page) { launchSingleTop = true }
                    }
                }
                val pictures = sharedPictures.value
                LaunchedEffect(pictures) {
                    if (pictures.isEmpty()) return@LaunchedEffect
                    sharedPictures.value = emptyList()
                    // Sharing a picture is already using Demeter: no welcome page in the way.
                    viewModel.onboarded = true
                    nav.goToToday()
                    viewModel.readPictures(pictures) { if (it.needReview > 0) askedPage.value = "review" }
                }
            }
        }
    }

    // A notification tap or a share while Demeter is already open lands here.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        read(intent)
    }

    override fun onStart() {
        super.onStart()
        // Opening Demeter is the best moment to look for new screenshots; a background job
        // covers the rest of the time.
        val app = application as DemeterApp
        app.appScope.launch { CapturePass.run(app, "app_open") }
    }
}
