package app.flickwallet.model

internal class Lease<T : AutoCloseable>(private val value: T) {
    private val lock = Any()
    private var users = 0
    private var dropped = false

    fun acquire(): T? = synchronized(lock) {
        if (dropped) null else value.also { users++ }
    }

    fun release() {
        val close = synchronized(lock) {
            check(users > 0) { "release without a lease" }
            users--
            dropped && users == 0
        }
        if (close) value.close()
    }

    fun discard() {
        val close = synchronized(lock) {
            if (dropped) return
            dropped = true
            users == 0
        }
        if (close) value.close()
    }
}
