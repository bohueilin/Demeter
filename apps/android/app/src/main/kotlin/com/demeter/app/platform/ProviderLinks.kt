package com.demeter.app.platform

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.demeter.domain.model.Provider

/**
 * Where each provider lives on the web. Demeter never loads these itself — it hands the URL
 * to Android, which opens the provider's own app when installed (all five publish Digital
 * Asset Links for their domains) or the browser otherwise. That is why opening them needs no
 * INTERNET permission.
 */
object ProviderLinks {

    // Demeter's own pages.
    const val PRIVACY_POLICY = "https://github.com/bohueilin/Demeter/blob/main/docs/PRIVACY_POLICY.md"
    const val MAC_HELPER = "https://github.com/bohueilin/Demeter/blob/main/apps/bridge/README.md"

    fun homeUrl(provider: Provider): String = when (provider) {
        Provider.OPENAI -> "https://chatgpt.com"
        Provider.ANTHROPIC -> "https://claude.ai"
        Provider.GOOGLE -> "https://gemini.google.com/app"
        Provider.PERPLEXITY -> "https://www.perplexity.ai"
        Provider.MUSE -> "https://muse.ai"
    }

    /**
     * The page that shows remaining usage and the next reset, where one is published.
     * Muse has no addressable usage page (it is a section of its Settings dialog), so it
     * falls back to the app's home.
     */
    fun usageUrl(provider: Provider): String = when (provider) {
        Provider.OPENAI -> "https://chatgpt.com/codex/settings/usage"
        Provider.ANTHROPIC -> "https://claude.ai/settings/usage"
        Provider.GOOGLE -> "https://gemini.google.com/usage"
        Provider.PERPLEXITY -> "https://www.perplexity.ai/account/usage"
        Provider.MUSE -> homeUrl(provider)
    }

    fun viewIntent(url: String): Intent =
        Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun openHome(context: Context, provider: Provider) = open(context, homeUrl(provider))

    fun openUsage(context: Context, provider: Provider) = open(context, usageUrl(provider))

    /** Does nothing on a phone with no app for web pages. */
    fun open(context: Context, url: String) {
        runCatching { context.startActivity(viewIntent(url)) }
    }
}
