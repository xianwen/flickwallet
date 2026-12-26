package app.flickwallet.time

data class Outstanding(val children: List<String>, val leases: List<String>, val elapsedMs: Long)
