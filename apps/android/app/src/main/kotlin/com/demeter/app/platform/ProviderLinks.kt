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

    /** True when [usageUrl] lands directly on the usage screen rather than the app's home. */
    fun hasUsagePage(provider: Provider): Boolean = provider != Provider.MUSE

    fun viewIntent(url: String): Intent =
        Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun openHome(context: Context, provider: Provider) {
        runCatching { context.startActivity(viewIntent(homeUrl(provider))) }
    }

    fun openUsage(context: Context, provider: Provider) {
        runCatching { context.startActivity(viewIntent(usageUrl(provider))) }
    }
}
