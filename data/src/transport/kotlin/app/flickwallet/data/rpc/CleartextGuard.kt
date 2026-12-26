package app.flickwallet.data.rpc

import java.net.InetAddress
import java.net.UnknownServiceException
import app.flickwallet.data.btc.electrum.ElectrumAddress
import okhttp3.Interceptor
import okhttp3.Response

object CleartextGuard : Interceptor {
    fun allowed(host: String): Boolean {
        val h = host.lowercase().removePrefix("[").removeSuffix("]")
        if (ElectrumAddress.isOnion(h)) return false
        return h == "localhost" || h == "127.0.0.1" || h == "::1" || ElectrumAddress.plainTcpAllowed(h)
    }

    fun connectAllowed(host: String, address: InetAddress?): Boolean {
        if (!allowed(host)) return false
        if (!host.lowercase().trimEnd('.').endsWith(".local")) return true
        return address != null && (address.isLoopbackAddress || ElectrumAddress.isPrivateAddress(address))
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val url = chain.request().url
        if (!url.isHttps && !allowed(url.host)) throw UnknownServiceException("Not encrypted: plain http to ${url.host} is refused")
        return chain.proceed(chain.request())
    }

    object Network : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val url = chain.request().url
            if (!url.isHttps) {
                val address = chain.connection()?.route()?.socketAddress?.address
                if (!connectAllowed(url.host, address)) throw UnknownServiceException("Not encrypted: plain http to ${url.host} is refused")
            }
            return chain.proceed(chain.request())
        }
    }
}
