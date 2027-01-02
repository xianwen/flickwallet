package app.flickwallet.data.store

internal object Schema {
    val MIGRATIONS: List<List<String>> = SqlSteps.STEPS

    val VERSION: Int get() = MIGRATIONS.size
}

enum class Table { WALLET, ACCOUNT, BALANCE, PRICE, TX, ENDPOINT, LIVE_CURSOR, META, HISTORY_PROGRESS, BLOCK_TIME, WALLET_META, PHRASE_SCAN, ASSET_SORT, BTC_SCAN, NOTIFY, WALLET_GROUP, ACCOUNT_KEY, ADDRESS_BOOK }
