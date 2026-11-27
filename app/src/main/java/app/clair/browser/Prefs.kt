package app.clair.browser

import androidx.appcompat.app.AppCompatDelegate

object Prefs {
    const val SEARCH_ENGINE = "search_engine"
    const val BLOCK_POPUPS = "block_popups"
    const val BLOCK_REDIRECTS = "block_redirects"
    const val BLOCK_TP_COOKIES = "block_third_party_cookies"
    const val HTTPS_ONLY = "https_only"
    const val CLEAR_ON_EXIT = "clear_on_exit"
    const val THEME = "theme"
    const val TEXT_SIZE = "text_size"
    const val BAR_BOTTOM = "bar_bottom"
    const val JAVASCRIPT = "javascript"

    private val ENGINES = mapOf(
        "duckduckgo" to "https://duckduckgo.com/?q=",
        "qwant" to "https://www.qwant.com/?q=",
        "startpage" to "https://www.startpage.com/do/search?q=",
        "brave" to "https://search.brave.com/search?q=",
        "ecosia" to "https://www.ecosia.org/search?q=",
        "mojeek" to "https://www.mojeek.com/search?q="
    )

    fun searchUrl(key: String?): String = ENGINES[key] ?: ENGINES.getValue("duckduckgo")

    fun nightMode(value: String?): Int = when (value) {
        "light" -> AppCompatDelegate.MODE_NIGHT_NO
        "dark" -> AppCompatDelegate.MODE_NIGHT_YES
        else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
    }
}
