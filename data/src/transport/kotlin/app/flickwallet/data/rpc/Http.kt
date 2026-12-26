package app.flickwallet.data.rpc

import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient

object Http {
    const val MAX_IDLE = 8

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(okhttp3.ConnectionPool(MAX_IDLE, 5, TimeUnit.MINUTES))
            .connectTimeout(3, TimeUnit.SECONDS)
            .pingInterval(30, TimeUnit.SECONDS)
            .addInterceptor(CleartextGuard)
            .addNetworkInterceptor(CleartextGuard.Network)
            .followSslRedirects(false)
            .build()
    }
}
