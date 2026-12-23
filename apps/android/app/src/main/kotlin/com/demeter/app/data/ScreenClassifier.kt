package com.demeter.app.data

import com.demeter.app.platform.OcrLine
import com.demeter.domain.model.Provider

/**
 * Decides whether a screenshot's OCR is a provider usage screen, and whose.
 *
 * A usage screen shows a percentage marked "used", "left" or "remaining" plus some reset or limit
 * wording. Demeter's own screens never are: they show Demeter's numbers, not the provider's.
 *
 * Provider evidence is scored per app: the app's own name or model names count 3, a phrase only
 * its usage screen uses counts 2, and a phrase several apps share ("Weekly limit") counts 1. A
 * line adds at most one signal per app, and every signal it matches is then used up, so
 * repeating words down the screen is not more evidence.
 *
 * HIGH needs a usage screen, specific (2- or 3-point) signals worth 4 or more for one app
 * including at least one of its usage-screen phrases, and no specific signal for any other app.
 * Names alone never reach HIGH: other apps that resell Claude list "Claude Opus" too. Anything
 * less is LOW; the provider is then the best guess when one app scores highest, or null on a tie.
 */
object ScreenClassifier {

    enum class Confidence { HIGH, LOW }

    data class Result(
        val provider: Provider?,
        val confidence: Confidence,
        val isUsageScreen: Boolean,
        /** What was found, in plain words, in the order found: for the audit log and debugging. */
        val signals: List<String>,
    )

    private class Signal(val provider: Provider, val weight: Int, val name: String, pattern: String) {
        val regex = Regex(pattern, RegexOption.IGNORE_CASE)
    }

    private val SIGNALS = listOf(
        Signal(Provider.ANTHROPIC, 3, "claude", """\bclaude\b"""),
        Signal(Provider.ANTHROPIC, 3, "fable", """\bfable\b"""),
        Signal(Provider.ANTHROPIC, 3, "opus", """\bopus\b"""),
        Signal(Provider.ANTHROPIC, 3, "sonnet", """\bsonnet\b"""),
        Signal(Provider.ANTHROPIC, 2, "current session", """\bcurrent session\b"""),
        Signal(Provider.ANTHROPIC, 2, "all models", """\ball models\b"""),
        Signal(Provider.ANTHROPIC, 2, "plan usage limits", """\bplan usage limits\b"""),
        Signal(Provider.ANTHROPIC, 2, "Max plan tier", """\bmax\s*\((?:5|20)x\)"""),
        Signal(Provider.OPENAI, 3, "chatgpt", """\bchatgpt\b"""),
        Signal(Provider.OPENAI, 3, "codex", """\bcodex\b"""),
        Signal(Provider.OPENAI, 3, "openai", """\bopenai\b"""),
        Signal(Provider.OPENAI, 2, "5 hour usage limit", """\b5[\s-]*(?:hours?|hrs?|h)\s+usage limit\b"""),
        Signal(Provider.OPENAI, 2, "weekly usage limit", """\bweekly usage limit\b"""),
        Signal(Provider.OPENAI, 2, "usage limit resets", """\busage limit resets\b"""),
        Signal(Provider.OPENAI, 2, "full reset", """\bfull reset\b"""),
        Signal(Provider.GOOGLE, 3, "gemini", """\bgemini\b"""),
        Signal(Provider.GOOGLE, 3, "google ai pro/ultra", """\bgoogle\s+ai\s+(?:pro|ultra)\b"""),
        Signal(Provider.GOOGLE, 2, "ai pro/ultra", """\bai\s+(?:pro|ultra)\b"""),
        Signal(Provider.GOOGLE, 2, "current usage", """\bcurrent usage\b"""),
        Signal(Provider.GOOGLE, 2, "updated … ago", """\bupdated\s+(?:just now|\d+\s*(?:mins?|minutes?)\s+ago)\b"""),
        Signal(Provider.PERPLEXITY, 3, "perplexity", """\bperplexity\b"""),
        Signal(Provider.PERPLEXITY, 2, "included in pro", """\bincluded in pro\b"""),
        Signal(Provider.PERPLEXITY, 2, "computer usage", """\bcomputer usage\b|^computer$"""),
        Signal(Provider.PERPLEXITY, 2, "comet", """\bcomet\b"""),
        Signal(Provider.PERPLEXITY, 2, "pro search", """\bpro search(?:es)?\b"""),
        Signal(Provider.PERPLEXITY, 2, "research queries", """\bresearch queries\b"""),
        Signal(Provider.MUSE, 3, "muse", """\bmuse\b"""),
        Signal(Provider.MUSE, 3, "meta ai", """\bmeta ai\b"""),
        Signal(Provider.MUSE, 2, "muse tokens", """\bmuse tokens\b"""),
        // Its Settings screen shows the usage row but never the app's name; these entries are its own.
        Signal(Provider.MUSE, 2, "secure credentials store", """^secure credentials store$"""),
        Signal(Provider.MUSE, 2, "messaging channels", """^messaging channels$"""),
        Signal(Provider.MUSE, 2, "voice and avatar", """^voice and avatar$"""),
        Signal(Provider.MUSE, 2, "additional tokens", """\badditional tokens\b"""),
    ) + listOf(Provider.GOOGLE, Provider.PERPLEXITY, Provider.MUSE).map {
        Signal(it, 1, "weekly limit", """\bweekly limit\b""")
    }

    private val USAGE_FIGURE = Regex("""\b\d{1,3}\s*%\s*(?:used|left|remaining)\b""", RegexOption.IGNORE_CASE)
    private val RESET_OR_LIMIT = Regex(
        """\bresets?\b|\b(?:usage|weekly|daily|monthly|session|\d+[\s-]*hours?)\s+(?:usage\s+)?limits?\b""",
        RegexOption.IGNORE_CASE,
    )
    // Text only Demeter's own screens show: its name, buttons and reminder state, the import
    // review's "84% used · 16% left", and its compact spans ("· in 58m", "Updated 3d ago").
    // Review shows the very numbers Demeter refused to apply, so its title, card header
    // ("Usage as of 3m ago"), buttons and row joiner ("16% left · resets …") all count. The
    // joiner still matches when OCR drops the bullet, the colon, or the small "·" itself
    // (or reads it as "-"). Codex's terminal "62% left (resets 15:50)" is not matched.
    private val DEMETER_OWN = Regex(
        """\bdemeter\b|^(?:import|save) \d+ windows?$|\bupdate usage\b|\badd window\b|\breminders (?:on|off|blocked)\b|""" +
            """\d% used\s*[·•.]\s*\d{1,3}% left|(?:^|[·•.]\s*)in \d+[dhm]\b|\bupdated \d+[dhm]\b|""" +
            """\breview \d* ?screenshots?\b|^usage as of (?:just now|\d+[dhm]\b)|\bshow all accounts\b|\bsuggested next\b|\ba day uses it all\b|\breset is set when you first use it\b|\badd as new \w+ account\b|""" +
            """(?:\d% left|\bused up|\bremaining not shown)\s*[·•.\-–]?\s*(?:resets\b|no reset time read\b)""",
        RegexOption.IGNORE_CASE,
    )
    // The widget's age line ("as of 9:14 AM", "as of Nov 24", or before the figure on a one-line
    // row) and its stale-row line. Its "Demeter" title can be cut short on a narrow widget, and
    // these are then the only sign whose numbers they are. They count only when no app's own
    // usage-screen phrase is on screen, so a provider page that says "as of" is still read.
    private val WIDGET_OWN = Regex(
        """^as of (?:\d{1,2}:\d{2}|[a-z]{3,9}\.? \d{1,2}\b)|\breset passed\s*[·•.\-–]?\s*check usage\b""",
        RegexOption.IGNORE_CASE,
    )
    private val USAGE_PHRASES = SIGNALS.filter { it.weight == 2 }

    fun classify(lines: List<OcrLine>): Result {
        val texts = lines.map { it.text.trim() }.filter { it.isNotEmpty() }
        val own = texts.firstOrNull { DEMETER_OWN.containsMatchIn(it) }
            ?: texts.firstOrNull { WIDGET_OWN.containsMatchIn(it) }
                ?.takeIf { texts.none { t -> USAGE_PHRASES.any { it.regex.containsMatchIn(t) } } }
        own?.let { return Result(null, Confidence.LOW, false, listOf("Demeter's own screen: $it")) }
        val signals = mutableListOf<String>()

        val figure = texts.firstOrNull { USAGE_FIGURE.containsMatchIn(it) }
        val wording = texts.firstOrNull { RESET_OR_LIMIT.containsMatchIn(it) }
        signals += figure?.let { "usage figure: $it" } ?: "no percentage saying used, left or remaining"
        signals += wording?.let { "reset or limit wording: $it" } ?: "no reset or limit wording"
        val isUsageScreen = figure != null && wording != null

        val found = mutableListOf<Signal>()
        val seen = mutableSetOf<Signal>()
        for (text in texts) {
            for (provider in Provider.entries) {
                val hits = SIGNALS.filter { it.provider == provider && it.regex.containsMatchIn(text) }
                val strongest = hits.filter { it !in seen }.maxByOrNull { it.weight }
                seen += hits
                if (strongest == null) continue
                found += strongest
                signals += "${provider.displayLabel} +${strongest.weight}: ${strongest.name}"
            }
        }

        fun score(p: Provider, minWeight: Int = 1) =
            found.filter { it.provider == p && it.weight >= minWeight }.sumOf { it.weight }
        val ranked = Provider.entries.sortedByDescending { score(it) }
        val best = ranked[0].takeIf { score(it) > score(ranked[1]) } // a tie (including 0–0) names no one
        val clear = isUsageScreen && best != null && score(best, minWeight = 2) >= 4 &&
            found.any { it.provider == best && it.weight == 2 } &&
            Provider.entries.none { it != best && score(it, minWeight = 2) > 0 }
        return Result(best, if (clear) Confidence.HIGH else Confidence.LOW, isUsageScreen, signals)
    }
}
