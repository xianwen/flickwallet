package app.flickwallet.ui

data class AddressGroup(val start: Int, val text: String, val bright: Boolean)

object AddressGroups {
    const val SIZE = 4
    const val HEAD_GROUPS = 2
    const val TAIL_CHARS = 6

    fun of(address: String): List<AddressGroup> {
        val n = address.length
        return address.chunked(SIZE).mapIndexed { i, g ->
            val start = i * SIZE
            AddressGroup(start, g, bright = i < HEAD_GROUPS || start + g.length > n - TAIL_CHARS)
        }
    }

    fun lines(address: String, perLine: Int): List<List<AddressGroup>> {
        val groups = of(address)
        if (groups.isEmpty()) return emptyList()
        val lines = (groups.size + perLine - 1) / perLine
        return groups.chunked((groups.size + lines - 1) / lines)
    }
}
