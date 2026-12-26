package app.flickwallet.data.rpc

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import app.flickwallet.data.json.JsonValue
import app.flickwallet.data.model.Hex
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

import app.flickwallet.data.net.StreamExchange
import app.flickwallet.sync.provider.SetupProbe
interface EthServerChecks {
    sealed interface Outcome {
        data object NoAnswer : Outcome

        data object CertNotTrusted : Outcome

        data object NotRpc : Outcome

        data object Refused : Outcome

        data object LaterNoAnswer : Outcome

        data class WrongChain(val chainId: Long) : Outcome

        data class Ok(val chainId: Long) : Outcome
    }

    suspend fun run(url: String, expectedChainId: Long, passed: (Int) -> Unit): Outcome
}

class HttpEthServerChecks(
    private val client: OkHttpClient = Http.client,
    private val stepMs: Long = STEP_MS,
) : EthServerChecks {
    override suspend fun run(url: String, expectedChainId: Long, passed: (Int) -> Unit): EthServerChecks.Outcome = withContext(Dispatchers.IO) {
        val c = client.newBuilder().callTimeout(stepMs, TimeUnit.MILLISECONDS).connectTimeout(stepMs, TimeUnit.MILLISECONDS).build()
        val body = """{"jsonrpc":"2.0","id":1,"method":"eth_chainId","params":[]}""".toRequestBody("application/json".toMediaType())
        val request = runCatching { Request.Builder().url(url).post(body).build() }.getOrNull() ?: return@withContext EthServerChecks.Outcome.NoAnswer
        var connected = false
        var refused = false
        val text = try {
            withTimeoutOrNull(stepMs + 1_000) {
                SetupProbe.inspect(request) { grant ->
                    StreamExchange.inspect(c, grant) { r ->
                        connected = true
                        refused = r.code == 401 || r.code == 403
                        passed(1)
                        r.body.source().let { s -> if (s.request(MAX_BYTES)) "" else s.readUtf8() }
                    }
                }
            } ?: return@withContext if (connected) EthServerChecks.Outcome.LaterNoAnswer else EthServerChecks.Outcome.NoAnswer
        } catch (e: javax.net.ssl.SSLException) {
            return@withContext if (isTrustFailure(e)) EthServerChecks.Outcome.CertNotTrusted else EthServerChecks.Outcome.NoAnswer
        } catch (e: java.io.IOException) {
            return@withContext if (connected) EthServerChecks.Outcome.LaterNoAnswer else EthServerChecks.Outcome.NoAnswer
        }
        if (refused) return@withContext EthServerChecks.Outcome.Refused
        val chain = runCatching { Hex.quantityLong(JsonValue.parse(text)["result"].string) }.getOrNull()
            ?: return@withContext EthServerChecks.Outcome.NotRpc
        passed(2)
        if (chain != expectedChainId) return@withContext EthServerChecks.Outcome.WrongChain(chain)
        passed(3)
        EthServerChecks.Outcome.Ok(chain)
    }

    private fun isTrustFailure(e: javax.net.ssl.SSLException): Boolean =
        e is javax.net.ssl.SSLPeerUnverifiedException ||
            generateSequence<Throwable>(e) { it.cause }.any { it is java.security.cert.CertificateException || it is java.security.cert.CertPathValidatorException }

    companion object {
        const val STEP_MS = 15_000L

        const val MAX_BYTES = 64L * 1024
    }
}
