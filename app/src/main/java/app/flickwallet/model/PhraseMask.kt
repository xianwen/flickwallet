package app.flickwallet.model

import app.flickwallet.nav.Route

object PhraseMask {
    const val BULLET = '•'

    val placeholders = listOf(
        "alpha", "bravo", "charlie", "delta", "echo", "foxtrot", "golf", "hotel",
        "india", "juliet", "kilo", "lima", "mike", "november", "oscar", "papa",
        "quebec", "romeo", "sierra", "tango", "uniform", "victor", "whiskey", "xray",
    )

    val active: Boolean get() = DebugEndpoints.allowScreenshots

    fun words(words: List<String>): List<String> =
        if (!active) words else List(words.size) { placeholders[it % placeholders.size] }

    fun bullets(text: String): String = text.map { if (it.isWhitespace()) it else BULLET }.joinToString("")

    fun showsPhrase(route: Route): Boolean =
        route is Route.Backup || route is Route.CheckPhrase || route is Route.PhraseView || route is Route.Import

    fun refusesShot(route: Route, masked: Boolean = active): Boolean = route.secure && !masked

    fun maskedText(text: String): Boolean =
        text.isEmpty() || text.all { it == BULLET || it.isWhitespace() } || text in placeholders
}
