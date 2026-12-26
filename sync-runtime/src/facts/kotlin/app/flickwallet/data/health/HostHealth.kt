package app.flickwallet.data.health

enum class Role { READ, HISTORY }

data class HostState(
    val host: String,
    val state: State = State.UNKNOWN,
    val reason: Reason? = null,
    val sinceMs: Long? = null,
    val roles: Set<Role> = READ,
) {
    enum class State { UNKNOWN, UP, SLOW, RATE_LIMITED, DOWN, STOPPED }

    enum class Reason(val words: String) {
        NO_ANSWER("No answer"),
        SERVER_ERROR("Server error"),
        WRONG_NETWORK("Wrong network"),
        BEHIND("Behind the network"),
        UNEXPECTED("Unexpected answer"),
        CERT_CHANGED("Certificate changed"),
        UNREADABLE("Unreadable"),
        ;

        companion object {
            fun of(error: String?): Reason {
                val e = error.orEmpty().lowercase()
                return when {
                    e.isEmpty() || e.startsWith("no answer") || e.contains("timeout") || e.contains("unreachable") || e.contains("network") -> NO_ANSWER
                    e.contains("certificate") -> CERT_CHANGED
                    e.contains("behind") -> BEHIND
                    e.contains("wrong") && e.contains("network") || e.contains("chain") -> WRONG_NETWORK
                    e.contains("tip ahead") || e.contains("range") || e.contains("malformed") || e.contains("bad ") -> UNEXPECTED
                    else -> SERVER_ERROR
                }
            }
        }
    }

    val down: Boolean get() = state == State.DOWN || state == State.STOPPED

    companion object {
        val READ: Set<Role> = setOf(Role.READ)
        val HISTORY: Set<Role> = setOf(Role.HISTORY)
        val BOTH: Set<Role> = setOf(Role.READ, Role.HISTORY)
    }
}

data class ChainHealth<C>(val chain: C, val hosts: List<HostState>) {
    fun down(role: Role): Boolean = hosts.filter { role in it.roles }.let { h -> h.isNotEmpty() && h.all { it.down } }

    val offline: Boolean get() = down(Role.READ)

    val answered: Boolean get() = hosts.any { Role.READ in it.roles && (it.state == HostState.State.UP || it.state == HostState.State.SLOW || it.state == HostState.State.RATE_LIMITED) }
}
