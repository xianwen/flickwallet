package app.flickwallet.data.format

data class FormatWords(
    val yesterdayAt: String = "yesterday %1\$s",
    val today: String = "today",
    val yesterday: String = "yesterday",
    val total: String = "Total",
    val ether: String = "Ether",
    val priceFrom: String = ", price from %1\$s",
    val sending: String = ", %1\$s sending",
    val noAnswer: String = ", %1\$s no answer yet",
    val receiving: String = ", %1\$s receiving",
    val onNetwork: String = "%1\$s on %2\$s",
) {
    companion object {
        val EN = FormatWords()
        private val SLOT = Regex("%([1-9])\\\$s")

        fun fill(pattern: String, vararg args: String): String =
            SLOT.replace(pattern) { m -> args.getOrNull(m.groupValues[1].toInt() - 1) ?: m.value }
    }
}
