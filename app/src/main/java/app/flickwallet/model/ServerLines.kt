package app.flickwallet.model

import app.flickwallet.data.format.HomeFormat
import app.flickwallet.data.price.PricePair
import app.flickwallet.data.price.PriceSourceStatus

data class ServerLine(val host: String, val line: String, val pill: Pill?)

object ServerLines {
    fun ms(v: Long) = "$v ms"

    fun breakable(host: String) = host.replace("-", "‑").replace(".", ".​")

    fun priceName(id: String) = when (id) {
        "coinbase" -> "Coinbase"
        "kraken" -> "Kraken"
        "chainlink" -> "Chainlink"
        else -> id.replaceFirstChar { it.uppercase() }
    }

    fun prices(status: List<PriceSourceStatus>, order: Map<PricePair, List<String>>): List<ServerLine> {
        val byName = status.associateBy { it.name }
        fun served(name: String, pair: PricePair) = byName[name]?.let { s -> s.pairs[pair]?.ok ?: (s.ok == true) } == true
        val inUse = order.entries.mapNotNull { (pair, names) -> names.firstOrNull { served(it, pair) }?.let { it to pair } }.groupBy({ it.first }, { it.second })
        return sortedSources(status, order).map { s ->
            val name = priceName(s.name)
            val used = inUse[s.name].orEmpty().toSet()
            val role = when {
                used.isEmpty() -> "Backup"
                used.containsAll(order.keys) -> "In use"
                else -> "In use for " + used.sortedBy { it.ordinal }.joinToString(if (used.size > 2) ", " else " and ") { it.key }
            }
            when (s.ok) {
                null -> ServerLine(name, role, null)
                false -> {
                    val e = s.lastError.orEmpty()
                    when {
                        e == "HTTP 429" -> ServerLine(name, role, Pill.RATE_LIMITED)
                        e.isEmpty() || e.startsWith("no answer") -> ServerLine(name, "No answer", Pill.DOWN)
                        else -> ServerLine(name, e.replaceFirstChar { it.uppercase() }, Pill.DOWN)
                    }
                }
                true -> ServerLine(name, role + (s.latencyMs?.let { ", ${ms(it)}" } ?: ""), if (s.slow) Pill.SLOW else Pill.UP)
            }
        }
    }

    private fun sortedSources(status: List<PriceSourceStatus>, order: Map<PricePair, List<String>>): List<PriceSourceStatus> {
        val rank = (order[PricePair.BTC_USD].orEmpty() + order.values.flatten()).distinct()
        return status.sortedBy { rank.indexOf(it.name).let { i -> if (i < 0) Int.MAX_VALUE else i } }
    }

    fun priceGroups(status: List<PriceSourceStatus>, order: Map<PricePair, List<String>>): List<List<Pill?>> {
        val pills = sortedSources(status, order).zip(prices(status, order)).associate { (s, line) -> s.name to line.pill }
        val byName = status.associateBy { it.name }
        return order.map { (pair, names) -> names.map { n -> if (byName[n]?.downPairs?.contains(pair) == true) Pill.DOWN else pills[n] } }
    }

    fun pricesNote(status: List<PriceSourceStatus>, savedAtMs: Long?, clock: (Long) -> String = { HomeFormat.clock(it) }): String? =
        if (status.isNotEmpty() && status.all { it.ok == false } && savedAtMs != null) "Using prices from ${clock(savedAtMs)}" else null
}

data class EndpointHealth(val issues: Int, val allDown: Boolean) {
    val text: String? get() = when (issues) {
        0 -> null
        1 -> "1 issue"
        else -> "$issues issues"
    }

    companion object {
        private fun works(p: Pill) = p != Pill.DOWN && p != Pill.WRONG

        fun of(input: ServerList.Input, priceGroups: List<List<Pill?>>): EndpointHealth {
            val chains = input.chains.filter { it.account }
            val issues = chains.count(ServerList::paused) + priceGroups.count { g -> g.isNotEmpty() && g.all { it != null && !works(it) } }
            val capabilities = chains.count { it.servers.isNotEmpty() || it.own?.on == true } + priceGroups.count { it.isNotEmpty() }
            return EndpointHealth(issues, allDown = issues > 0 && issues == capabilities)
        }
    }
}
