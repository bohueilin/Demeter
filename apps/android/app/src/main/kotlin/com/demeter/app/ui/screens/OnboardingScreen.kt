package com.demeter.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * Zero permission or consent prompts here — the first system prompt a user ever sees
 * is POST_NOTIFICATIONS, after they enable a reminder. Everything is local; even email
 * reminders are a mailto: hand-off to the user's own mail app — no sign-in exists anywhere.
 */
@Composable
fun OnboardingScreen(onContinueLocally: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            // Large text must never push "Continue locally" off a screen that cannot scroll:
            // that would leave no way into the app. Short content still centres (min height kept).
            .verticalScroll(rememberScrollState())
            .padding(28.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text("🌾", style = MaterialTheme.typography.displayLarge)
        Spacer(Modifier.height(20.dp))
        Text(
            "Know what remains.\nUse it before it resets.",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(20.dp))
        Benefit("One glanceable place for your ChatGPT, Claude, Gemini, Perplexity, and Muse usage allowances.")
        Benefit("Truthful reminders before resets — with the age of the data always visible.")
        Benefit("Keeps itself current if you let it: a screenshot of a usage page, or a helper on your Mac, is all it needs.")
        Benefit("Local-first. Demeter never asks for your provider passwords and has no network access.")
        Spacer(Modifier.height(32.dp))
        Button(onClick = onContinueLocally, modifier = Modifier.fillMaxWidth()) {
            Text("Continue locally")
        }
        Spacer(Modifier.height(10.dp))
        Text(
            "Email reminders are optional and use your own mail app — add an address later in Settings.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun Benefit(text: String) {
    Row(Modifier.padding(vertical = 6.dp)) {
        Text("·", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}
