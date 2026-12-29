package com.demeter.app.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.demeter.app.R
import com.demeter.app.ui.theme.DemeterColors
import com.demeter.domain.model.Provider

/** What Demeter is for, what it looks like, and the three steps to use it. Asks for nothing. */
@Composable
fun OnboardingScreen(onStart: () -> Unit, onExample: () -> Unit) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Scaffold(bottomBar = { MainButton("Get started", onClick = onStart) }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = PAGE_WIDTH).fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(20.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // An icon layer: launchers, too, show only its middle two thirds.
                    Image(painterResource(R.mipmap.ic_launcher_fg), contentDescription = null, Modifier.size(44.dp).clip(CircleShape).scale(1.5f))
                    Spacer(Modifier.width(12.dp))
                    Text("Demeter", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.height(24.dp))
                Text(
                    "Use what you have left before it resets",
                    style = MaterialTheme.typography.headlineLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { heading() },
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "Your AI plans reset on a schedule, and what you don't use usually doesn't carry over. Demeter shows which one to use next.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = quiet,
                )
                Spacer(Modifier.height(20.dp))
                ExampleCard()
                TextButton(onClick = onExample, Modifier.align(Alignment.End)) { Text("See the full example") }
                Spacer(Modifier.height(4.dp))
                Step(1, "Open a tool's usage page")
                Step(2, "Take a screenshot and choose it in Demeter", "It reads what's left and when it resets.")
                Step(3, "Use the one in red")
                Spacer(Modifier.height(12.dp))
                Text(
                    "No sign-in. No internet access. Your numbers stay on this phone.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = quiet,
                )
            }
        }
    }
}

/** The red card from Today with made-up numbers, so the first screen already shows the point. */
@Composable
private fun ExampleCard() = Card(
    Modifier.fillMaxWidth().semantics(mergeDescendants = true) { },
    shape = RoundedCornerShape(24.dp),
    colors = CardDefaults.cardColors(containerColor = DemeterColors.UseNext, contentColor = Color.White),
) {
    Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
        ProviderBadge(Provider.ANTHROPIC, diameter = 44.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text("Example", style = MaterialTheme.typography.labelLarge)
            Text("Use Claude next", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text("72% left. Resets in 2 days.", style = MaterialTheme.typography.bodyLarge)
        }
    }
}

/** One numbered step of how to use Demeter; [content] is what the step needs, under its text. */
@Composable
internal fun Step(number: Int, title: String, detail: String? = null, content: @Composable () -> Unit = {}) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.padding(vertical = 8.dp)) {
        val circle = with(LocalDensity.current) { 28.sp.toDp() } // grows with the number in it
        Box(Modifier.size(circle).clip(CircleShape).background(colors.primaryContainer), Alignment.Center) {
            Text("$number", Modifier.semantics { contentDescription = "Step $number" }, style = MaterialTheme.typography.labelLarge, color = colors.onPrimaryContainer)
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f).padding(top = 3.dp)) {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            detail?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant) }
            content()
        }
    }
}
