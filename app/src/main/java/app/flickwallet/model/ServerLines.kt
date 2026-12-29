package app.flickwallet.model

import app.flickwallet.R
import app.flickwallet.data.price.PricePair
import app.flickwallet.data.price.PriceSourceStatus

data class ServerLine(val host: String, val role: PriceRole, val pairs: Set<PricePair>, val pill: Pill?)

enum class PriceRole { IN_USE, IN_USE_FOR_SOME, BACKUP }

object ServerLines {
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
                used.isEmpty() -> PriceRole.BACKUP
                used.containsAll(order.keys) -> PriceRole.IN_USE
                else -> PriceRole.IN_USE_FOR_SOME
            }
            val pill = when (s.ok) {
                null -> null
                false -> if (s.lastError == "HTTP 429") Pill.RATE_LIMITED else Pill.DOWN
                true -> if (s.slow) Pill.SLOW else Pill.UP
            }
            ServerLine(name, role, used, pill)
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
}

data class EndpointHealth(val issues: Int, val allDown: Boolean) {
    val text: String? get() = when (issues) {
        0 -> null
        1 -> AppText(R.string.settings_one_issue)
        else -> AppText(R.string.settings_issues, issues)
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
