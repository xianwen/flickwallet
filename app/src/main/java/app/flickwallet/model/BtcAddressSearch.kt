package app.flickwallet.model

object BtcAddressSearch {
    fun filtering(query: String): Boolean = normalize(query).isNotEmpty()

    private const val SCHEME = "bitcoin:"

    fun normalize(query: String): String {
        var s = query.filterNot { it.isWhitespace() }
        if (s.startsWith(SCHEME, ignoreCase = true)) s = s.substring(SCHEME.length).substringBefore('?')
        return s.lowercase()
    }

    fun hits(query: String, address: String): List<IntRange>? {
        val q = normalize(query)
        if (q.isEmpty()) return emptyList()
        val a = address.filterNot { it.isWhitespace() }.lowercase()
        val out = ArrayList<IntRange>()
        var from = a.indexOf(q)
        while (from >= 0) {
            val end = from + q.length - 1
            val last = out.lastOrNull()
            if (last != null && from <= last.last) out[out.lastIndex] = last.first..end else out += from..end
            from = a.indexOf(q, from + 1)
        }
        return out.ifEmpty { null }
    }
}
