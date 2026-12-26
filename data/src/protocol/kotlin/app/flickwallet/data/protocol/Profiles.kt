package app.flickwallet.data.protocol

import app.flickwallet.sync.Budget
import app.flickwallet.sync.HeadBounds
import app.flickwallet.sync.RangeLimits
import app.flickwallet.sync.Route
import app.flickwallet.sync.Routes

object TronProfile {
    const val POLL_MS = 60_000L
    const val PAGE_PAUSE_MS = 250L
    const val BLOCK_MS = 3_000L
    const val MAX_AHEAD_BLOCKS = 1_200L
    const val FUTURE_MS = 60_000L
    const val RETAIN_BLOCKS = 2L
    val bounds = HeadBounds(BLOCK_MS, MAX_AHEAD_BLOCKS, FUTURE_MS, RETAIN_BLOCKS)
    const val NEGATIVE_NEEDS = 2
    const val EXPIRY_MARGIN_MS = 60_000L
    const val ENDED_WATCH_MS = 24 * 3_600_000L
    const val FEE_ROWS = 500
    const val WATCH_ROWS = 50
    const val SENDER_ROWS = 10
    const val SENDER_TRIES = 3
    const val SIGNER_CALLS = 512

    const val VALIDITY_MS = 10 * 60_000L
    const val SIGN_MARGIN_MS = 60_000L
    const val TRX_BYTES = 280L
    const val TRC20_BYTES = 350L
    const val ENERGY_MARGIN_PERCENT = 30L

    val node = Budget(5.0, 10)
    val history = Budget(1.0, 1)
    val mainnet = Routes(
        Route("trongrid", "https://api.trongrid.io", node, pages = history),
        Route("publicnode", "https://tron-rpc.publicnode.com", node),
        Route("tronstack", "https://api.tronstack.io", node),
    )
    val nile = Routes(
        Route("trongrid-nile", "https://nile.trongrid.io", node, pages = history),
        Route("nileex", "https://api.nileex.io", node),
    )

    init {
        require(SIGN_MARGIN_MS in 1 until VALIDITY_MS && EXPIRY_MARGIN_MS > 0)
        require(TRX_BYTES > 0 && TRC20_BYTES > 0 && ENERGY_MARGIN_PERCENT >= 0)
        require(POLL_MS > 0 && PAGE_PAUSE_MS > 0 && WATCH_ROWS > 0 && ENDED_WATCH_MS > 0)
        for (network in listOf(mainnet, nile)) {
            require(NEGATIVE_NEEDS in 1..network.ordered.size && network.ordered.any { it.pages != null })
        }
    }
}

object EthProfile {
    const val MAX_BEHIND = 9_000L
    const val MAX_TOPICS = 1_000
    const val MAX_RESPONSE_BYTES = 2_000_000L
    const val PAGE_PAUSE_MS = 250L
    const val MIN_REQUEST_MS = 1_000L
    const val MAINNET_FLOOR = 4_634_748L
    const val SEPOLIA_FLOOR = 4_848_135L

    private fun rpc(id: String, host: String) = Route(id, "https://$host", Budget(10.0, 20),
        range = RangeLimits(1_000, 100), socket = "wss://$host")

    val mainnet = Routes(
        rpc("publicnode", "ethereum-rpc.publicnode.com"),
        Route("drpc", "https://eth.drpc.org", Budget(20.0, 25), range = RangeLimits(100, 3), socket = "wss://eth.drpc.org"),
    )
    val sepolia = Routes(rpc("publicnode-sepolia", "ethereum-sepolia-rpc.publicnode.com"))

    init {
        require(MAX_TOPICS > 0 && MAX_RESPONSE_BYTES > 0 && PAGE_PAUSE_MS > 0 && MIN_REQUEST_MS > 0)
        for (network in listOf(mainnet, sepolia)) {
            require(network.ordered.all { checkNotNull(it.range).blocks <= MAX_BEHIND })
        }
    }
}
