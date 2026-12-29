package com.demeter.app.ui

import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.demeter.app.ui.screens.AccountDetailScreen
import com.demeter.app.ui.screens.AddAccountScreen
import com.demeter.app.ui.screens.CaptureScreen
import com.demeter.app.ui.screens.HistoryScreen
import com.demeter.app.ui.screens.MacHelperScreen
import com.demeter.app.ui.screens.OnboardingScreen
import com.demeter.app.ui.screens.ReminderEditorScreen
import com.demeter.app.ui.screens.ReviewScreen
import com.demeter.app.ui.screens.SettingsScreen
import com.demeter.app.ui.screens.TodayScreen
import com.demeter.app.ui.screens.UpdateScreen
import com.demeter.app.ui.screens.WindowEditorScreen

/** Shows Today with nothing behind it, so Back leaves the app. */
fun NavHostController.goToToday() = navigate("today") { popUpTo(graph.id) }

private fun optional(name: String) = listOf(navArgument(name) { type = NavType.StringType; nullable = true })

private fun String.with(name: String, value: String?) = if (value == null) this else "$this?$name=$value"

@Composable
fun DemeterNavHost(nav: NavHostController, viewModel: DemeterViewModel) {
    // Never past the first page: a second tap on Back while a page fades out would leave a blank screen.
    fun back() {
        if (nav.previousBackStackEntry != null) nav.popBackStack()
    }
    fun start() {
        viewModel.onboarded = true
        nav.goToToday()
    }
    fun update(accountId: String?) = nav.navigate("update".with("accountId", accountId))
    fun typeIn(accountId: String, limitId: String?) = nav.navigate("limit/$accountId".with("limitId", limitId))
    fun reminder(accountId: String, limitId: String) = nav.navigate("reminder/$accountId/$limitId")

    // Quick fades: these pages are opened many times a day, and numbers should never slide around.
    NavHost(
        navController = nav,
        startDestination = remember { if (viewModel.onboarded) "today" else "welcome" },
        enterTransition = { fadeIn(tween(200, easing = LinearOutSlowInEasing)) },
        exitTransition = { fadeOut(tween(125, easing = FastOutLinearInEasing)) },
        popEnterTransition = { fadeIn(tween(200, easing = LinearOutSlowInEasing)) },
        popExitTransition = { fadeOut(tween(125, easing = FastOutLinearInEasing)) },
    ) {
        composable("welcome") {
            OnboardingScreen(
                onStart = { nav.navigate("tools") },
                onExample = { viewModel.seedSamples(::start) },
            )
        }
        composable("tools") {
            AddAccountScreen(viewModel, ::back, onAdded = { accountId ->
                // Straight on to its numbers; Back from there is Today.
                start()
                update(accountId)
            })
        }
        composable("today") {
            TodayScreen(
                viewModel,
                onAddTool = { nav.navigate("tools") },
                onOpenTool = { nav.navigate("tool/$it") },
                onOpenSettings = { nav.navigate("settings") },
                onUpdate = ::update,
                onEditReminder = ::reminder,
                onOpenReview = { nav.navigate("review") },
                onOpenCapture = { nav.navigate("capture") },
                onOpenAutomatic = { nav.navigate("mac") },
            )
        }
        composable("update?accountId={accountId}", optional("accountId")) { entry ->
            // Reading pictures takes a few seconds. Someone who has gone on to another page stays there.
            fun stillHere() = nav.currentBackStackEntry?.id == entry.id
            UpdateScreen(
                viewModel,
                accountId = entry.arguments?.getString("accountId"),
                onBack = ::back,
                onSaved = { if (stillHere()) nav.goToToday() },
                onReview = {
                    if (stillHere()) {
                        nav.goToToday()
                        nav.navigate("review")
                    }
                },
                onTypeIn = ::typeIn,
                onOpenAutomatic = { nav.navigate("mac") },
            )
        }
        composable("limit/{accountId}?limitId={limitId}", optional("limitId")) { entry ->
            WindowEditorScreen(
                viewModel,
                accountId = entry.arguments?.getString("accountId").orEmpty(),
                windowId = entry.arguments?.getString("limitId"),
                onSaved = {
                    back()
                    // The steps for taking a screenshot are done with too.
                    if (nav.currentDestination?.route?.startsWith("update") == true) back()
                },
                onBack = ::back,
            )
        }
        composable("tool/{accountId}") { entry ->
            val accountId = entry.arguments?.getString("accountId").orEmpty()
            // A reminder tapped while another tool's page is open reuses that page: start it afresh,
            // so nothing it remembers about the one tool shows under the other's name.
            key(accountId) {
                AccountDetailScreen(
                    viewModel,
                    accountId,
                    onBack = ::back,
                    onUpdate = { update(accountId) },
                    onTypeIn = { typeIn(accountId, it) },
                    onEditReminder = { reminder(accountId, it) },
                    onOpenHistory = { nav.navigate("history".with("accountId", accountId)) },
                    onRemoved = nav::goToToday,
                )
            }
        }
        composable("reminder/{accountId}/{limitId}") { entry ->
            ReminderEditorScreen(
                viewModel,
                accountId = entry.arguments?.getString("accountId").orEmpty(),
                windowId = entry.arguments?.getString("limitId").orEmpty(),
                onBack = ::back,
            )
        }
        composable("review") { ReviewScreen(viewModel, ::back) }
        composable("capture") { CaptureScreen(viewModel, ::back) }
        composable("mac") { MacHelperScreen(viewModel, ::back) }
        composable("settings") {
            SettingsScreen(
                viewModel,
                ::back,
                onOpenCapture = { nav.navigate("capture") },
                onOpenMac = { nav.navigate("mac") },
                onOpenHistory = { nav.navigate("history") },
                onDeleted = nav::goToToday,
            )
        }
        composable("history?accountId={accountId}", optional("accountId")) { entry ->
            HistoryScreen(viewModel, entry.arguments?.getString("accountId"), ::back)
        }
    }
}
