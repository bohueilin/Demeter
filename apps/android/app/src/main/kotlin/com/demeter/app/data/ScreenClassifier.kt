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
        Signal(Provider.GOOGLE, 2, "updated … ago", """^updated\s+(?:just now|\d+\s*(?:mins?|minutes?)\s+ago)\b"""),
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
    // Words only Demeter's own pages, widget and reminders show, on a phone of either kind. Every one of them that has a
    // number has at least one of these: read back in, an old number would pass for a new one.
    private val DEMETER_OWN = Regex(
        """\bdemeter\b|^use (?:.+ )?next$|^check .+ first$|\b(?:add|update) my numbers\b|\babout \d+% a day until then\b|\bneeds a new number\b|""" +
            // "Screenshot 25 min ago", "From your Mac just now": an age, as a Mac names its files "Screenshot 2026-12-28 at…"
            """\b(?:screenshot|typed in|pasted|from your mac) (?:just now|yesterday|\d+ ?(?:min|h|days?)\b)|\bno new numbers from your mac\b|""" +
            // "checked 25 min ago", "checked 9:14 AM", "checked Nov 24"
            """\bchecked (?:just now|yesterday|[a-z]{3} \d|\d)|""" +
            """^is this right\b|\bit doesn.?t say\b|^remind me anyway$|^what it would say now$|\bupdated from (?:your|text you)\b|\bupdate (?:partly )?undone\b|""" +
            """\bnothing (?:else )?to suggest\b|\beverything is used up\b|\bevery tool with a number\b|""" +
            """^add a reset time$|^next reset: perplexity|^next reset: [^,]*[a-z][^,]*, .*(?:\bin \d|\btoday|\btomorrow)|\bdate unknown\b|""" +
            // A reminder cut short: "ChatGPT: 55% left · resets in 23h", "… · expires today", "You had 72%"
            """: \d{1,3}% left[^\w(]+(?:resets|expires)\b|\byou had(?: \d|$)""",
        RegexOption.IGNORE_CASE,
    )

    fun classify(lines: List<OcrLine>): Result {
        val texts = lines.map { it.text.trim() }.filter { it.isNotEmpty() }
        texts.firstOrNull(DEMETER_OWN::containsMatchIn)?.let { return Result(null, Confidence.LOW, false, listOf("Demeter's own screen: $it")) }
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
