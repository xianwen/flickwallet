package app.flickwallet.data.notify

enum class Origin { LOCAL, EXTERNAL }

enum class OutgoingNotice(
    private val local: Boolean,
    private val external: Boolean,
    private val ownTransfers: Boolean,
) {
    IN_APP_ONLY(local = false, external = false, ownTransfers = false),

    EXTERNAL_AND_OWN_TRANSFERS(local = false, external = true, ownTransfers = true),

    ALL(local = true, external = true, ownTransfers = true),
    ;

    fun posts(origin: Origin, ownTransfer: Boolean): Boolean =
        (ownTransfer && ownTransfers) || if (origin == Origin.LOCAL) local else external

    companion object {
        val CURRENT = EXTERNAL_AND_OWN_TRANSFERS
    }
}
