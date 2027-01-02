package app.flickwallet.core

import java.math.BigInteger
import app.flickwallet.core.rust.AddressCheck as RAddressCheck
import app.flickwallet.core.rust.ChainId as RChainId
import app.flickwallet.core.rust.CoreException
import app.flickwallet.core.rust.Network as RNetwork
import app.flickwallet.core.rust.EthRequest as REthRequest
import app.flickwallet.core.rust.bnbTokens as rBnbTokens
import app.flickwallet.core.rust.SignPlan as RSignPlan
import app.flickwallet.core.rust.Wallet
import app.flickwallet.core.rust.erc20TransferCalldata as rErc20TransferCalldata
import app.flickwallet.core.rust.feeLimits as rFeeLimits
import app.flickwallet.core.rust.keccak256 as rKeccak256
import app.flickwallet.core.rust.knownTokens as rKnownTokens
import app.flickwallet.core.rust.validateAddress as rValidateAddress
import app.flickwallet.core.rust.verifySigned as rVerifySigned
import app.flickwallet.core.rust.wordlist as rWordlist
import app.flickwallet.core.rust.BtcUtxo as RBtcUtxo
import app.flickwallet.core.rust.btcAddress as rBtcAddress
import app.flickwallet.core.rust.btcPlan as rBtcPlan
import app.flickwallet.core.rust.tronLimits as rTronLimits

import app.flickwallet.core.rust.SolanaPlan
import app.flickwallet.core.rust.qrMatrix
import app.flickwallet.core.rust.solanaAta as rustSolanaAta
import app.flickwallet.core.rust.solanaId as rustSolanaId
import app.flickwallet.core.rust.solanaMessage as rustSolanaMessage
object FlickCore {
    private val EMPTY_KECCAK = "c5d2460186f7233c927e7db2dcc703c0e500b653ca82273b7bfad8045d85a470"

    fun warmUp() {
        val hash = rKeccak256(ByteArray(0))
        check(hash.joinToString("") { "%02x".format(it) } == EMPTY_KECCAK) { "Rust core self-check failed" }
    }

    fun createWallet(words: Int = 12): WalletSecret {
        require(words == 12 || words == 24) { "words must be 12 or 24" }
        return WalletSecret(rust { Wallet.generate(words.toUByte()) })
    }

    fun importPhrase(phrase: String): WalletSecret = WalletSecret(rust { Wallet.fromPhrase(phrase) })

    fun wordIndices(secret: WalletSecret): IntArray {
        val packed = rust { secret.live().wordIndices() }
        try {
            return IntArray(packed.size / 2) { i ->
                ((packed[2 * i].toInt() and 0xff) shl 8) or (packed[2 * i + 1].toInt() and 0xff)
            }
        } finally {
            packed.fill(0)
        }
    }

    val wordlist: List<String> by lazy { rWordlist() }

    fun deriveAccounts(secret: WalletSecret, network: Network, indexes: List<Int>): List<Account> {
        require(indexes.all { it >= 0 }) { "account index must not be negative" }
        val accounts = rust { secret.live().deriveAccounts(network.r, indexes.map { it.toUInt() }) }
        return accounts.map { Account(it.index.toInt(), it.address, it.path) }
    }

    fun validateAddress(network: Network, input: String): AddressCheck =
        when (val r = rValidateAddress(RChainId.ETH, network.r, input.trim())) {
            is RAddressCheck.Valid -> AddressCheck.Valid(r.normalized)
            is RAddressCheck.BadChecksum -> AddressCheck.BadChecksum
            is RAddressCheck.Invalid -> AddressCheck.Invalid(r.reason)
        }

    fun sign(secret: WalletSecret, network: Network, account: Int, request: SendRequest): SignedTx =
        sign(secret, network, account, CorePlan.Eth(request)).let { SignedTx(it.id, it.raw) }

    fun verifySignedTx(network: Network, request: SendRequest, signed: SignedTx) =
        verify(network, CorePlan.Eth(request), signed.hash, signed.raw)

    fun sign(secret: WalletSecret, network: Network, account: Int, plan: CorePlan): Signed {
        require(account >= 0)
        val r = plan.r()
        val signed = rust { secret.live().sign(network.r, account.toUInt(), r) }
        return Signed(signed.id, signed.raw)
    }

    fun verify(network: Network, plan: CorePlan, id: String, raw: ByteArray) {
        val r = plan.r()
        rust { rVerifySigned(network.r, r, id, raw) }
    }

    fun chainKeys(secret: WalletSecret, network: Network, indexes: List<Int>, chains: List<ChainKind>): List<ChainKey> {
        require(indexes.all { it >= 0 }) { "account index must not be negative" }
        if (indexes.isEmpty() || chains.isEmpty()) return emptyList()
        val rows = rust { secret.live().chainKeys(network.r, indexes.map { it.toUInt() }, chains.map { it.r }) }
        return rows.map { ChainKey(it.index.toInt(), it.chain.kt, it.accountPub, it.address) }
    }

    fun validateAddress(chain: ChainKind, network: Network, input: String): AddressCheck =
        when (val r = rValidateAddress(chain.r, network.r, input.trim())) {
            is RAddressCheck.Valid -> AddressCheck.Valid(r.normalized)
            is RAddressCheck.BadChecksum -> AddressCheck.BadChecksum
            is RAddressCheck.Invalid -> AddressCheck.Invalid(r.reason)
        }

    fun tronLimits(): TronLimits = rTronLimits().let { TronLimits(it.maxFeeLimitSun.toLong(), it.maxValidityMs.toLong()) }

    fun solanaTokens(network: Network) = rKnownTokens(RChainId.SOLANA, network.r)
    fun solanaAta(owner: String, mint: String) = rust { rustSolanaAta(owner, mint) }
    fun solanaMessage(network: Network, plan: CorePlan.Solana) =
        rust { rustSolanaMessage(network.r, plan.record()) }
    fun solanaId(raw: ByteArray) = rust { rustSolanaId(raw) }

    private fun CorePlan.Solana.record(): SolanaPlan {
        require(amount > 0 && units > 0 && price >= 0)
        return SolanaPlan(from, to, amount.toULong(), mint, create, blockhash, units.toUInt(), price.toULong())
    }

    fun tronKnownTokens(network: Network): List<String> = rKnownTokens(RChainId.TRON, network.r)

    fun btcAddress(network: Network, accountXpub: String, change: Int, index: Int): String {
        require(change in 0..1 && index >= 0)
        return rust { rBtcAddress(network.r, accountXpub, change.toUInt(), index.toUInt()) }
    }

    fun validateBtcAddress(network: Network, input: String): AddressCheck =
        when (val r = rValidateAddress(RChainId.BTC, network.r, input.trim())) {
            is RAddressCheck.Valid -> AddressCheck.Valid(r.normalized)
            is RAddressCheck.BadChecksum -> AddressCheck.BadChecksum
            is RAddressCheck.Invalid -> AddressCheck.Invalid(r.reason)
        }

    fun btcPlan(network: Network, utxos: List<BtcUtxo>, to: String, amountSat: Long?, feeRateSatVb: Long): BtcPlan =
        rust { rBtcPlan(network.r, utxos.map { it.r() }, to, amountSat?.toULong(), feeRateSatVb.toULong()) }.let {
            BtcPlan(it.amountSat.toLong(), it.feeSat.toLong(), it.changeSat.toLong(), it.vbytes.toLong(), it.inputs.map { u -> u.kt() })
        }

    fun signBtc(secret: WalletSecret, network: Network, account: Int, request: BtcSendRequest): BtcSigned {
        require(account >= 0 && request.changeIndex >= 0 && request.feeRateSatVb > 0)
        val plan = btcPlan(network, request.utxos, request.to, request.amountSat, request.feeRateSatVb)
        val core = CorePlan.Btc(request.accountXpub, plan.coins, request.to, plan.amountSat, plan.feeSat, plan.changeSat, request.changeIndex)
        val s = sign(secret, network, account, core)
        return BtcSigned(s.id, s.raw, plan)
    }

    private fun BtcUtxo.r(): RBtcUtxo {
        require(vout >= 0 && valueSat >= 0 && change in 0..1 && index >= 0)
        return RBtcUtxo(txid, vout.toUInt(), valueSat.toULong(), change.toUInt(), index.toUInt())
    }

    private fun RBtcUtxo.kt() = BtcUtxo(txid, vout.toInt(), valueSat.toLong(), change.toInt(), index.toInt())

    private fun CorePlan.r(): RSignPlan = when (this) {
        is CorePlan.Eth -> request.r()
        is CorePlan.Bnb -> RSignPlan.Bnb(request.evm())
        is CorePlan.Btc -> {
            require(amountSat >= 0 && feeSat >= 0 && changeSat >= 0 && changeIndex >= 0)
            RSignPlan.Btc(
                accountXpub = accountXpub,
                inputs = inputs.map { it.r() },
                to = to,
                amountSat = amountSat.toULong(),
                feeSat = feeSat.toULong(),
                changeSat = changeSat.toULong(),
                changeIndex = changeIndex.toUInt(),
            )
        }
        is CorePlan.Solana -> RSignPlan.Solana(record())
        is CorePlan.Tron -> {
            require(amount >= 0 && feeLimitSun >= 0 && refBlockNum >= 0 && timestampMs >= 0 && expirationMs >= 0)
            RSignPlan.Tron(
                from = from,
                to = to,
                amount = amount.toULong(),
                token = token,
                feeLimitSun = feeLimitSun.toULong(),
                refBlockNum = refBlockNum.toULong(),
                refBlockId = refBlockId,
                timestampMs = timestampMs.toULong(),
                expirationMs = expirationMs.toULong(),
            )
        }
    }

    fun feeLimits(): FeeLimits = rFeeLimits().let {
        FeeLimits(it.maxGasLimit.toLong(), BigInteger(it.maxPriorityFeeWei), BigInteger(it.maxFeePerGasWei))
    }

    fun knownTokenContracts(network: Network): List<String> = rKnownTokens(RChainId.ETH, network.r)

    fun bnbTokenContracts(network: Network): List<String> = rBnbTokens(network.r)

    fun signBnb(secret: WalletSecret, network: Network, account: Int, request: SendRequest): SignedTx {
        val signed = sign(secret, network, account, CorePlan.Bnb(request))
        return SignedTx(signed.id, signed.raw)
    }

    fun verifyBnb(network: Network, request: SendRequest, signed: SignedTx) {
        verify(network, CorePlan.Bnb(request), signed.hash, signed.raw)
    }

    private fun SendRequest.r(): RSignPlan.Eth = with(evm()) {
        RSignPlan.Eth(chainId, nonce, maxFeeWei, maxPriorityWei, gasLimit, from, to, amount, token)
    }

    private fun SendRequest.evm(): REthRequest {
        require(nonce >= 0 && gasLimit >= 0 && chainId >= 0)
        return REthRequest(
            chainId = chainId.toULong(),
            nonce = nonce.toULong(),
            maxFeeWei = maxFeePerGas.decimal(),
            maxPriorityWei = maxPriorityFeePerGas.decimal(),
            gasLimit = gasLimit.toULong(),
            from = from,
            to = to,
            amount = amount.decimal(),
            token = token,
        )
    }

    fun erc20TransferCalldata(to: String, amount: BigInteger): ByteArray =
        rust { rErc20TransferCalldata(to, amount.decimal()) }

    fun keccak256(data: ByteArray): ByteArray = rKeccak256(data)

    fun qr(text: String): QrCode = rust { qrMatrix(text) }.let { QrCode(it.size.toInt(), it.modules) }

    private val ChainKind.r: RChainId
        get() = when (this) {
            ChainKind.ETH -> RChainId.ETH
            ChainKind.BNB -> RChainId.BNB
            ChainKind.BTC -> RChainId.BTC
            ChainKind.SOLANA -> RChainId.SOLANA
            ChainKind.TRON -> RChainId.TRON
        }

    private val RChainId.kt: ChainKind
        get() = when (this) {
            RChainId.ETH -> ChainKind.ETH
            RChainId.BNB -> ChainKind.BNB
            RChainId.BTC -> ChainKind.BTC
            RChainId.SOLANA -> ChainKind.SOLANA
            RChainId.TRON -> ChainKind.TRON
        }

    private val Network.r: RNetwork
        get() = when (this) {
            Network.MAINNET -> RNetwork.MAINNET
            Network.TESTNET -> RNetwork.TESTNET
        }

    private fun BigInteger.decimal(): String {
        require(signum() >= 0) { "amounts must not be negative" }
        return toString()
    }

    internal inline fun <T> rust(block: () -> T): T =
        try {
            block()
        } catch (e: CoreException) {
            throw e.toFailure()
        }

    @PublishedApi
    internal fun CoreException.toFailure(): CoreFailure = when (this) {
        is CoreException.InvalidPhrase -> CoreFailure.UnknownWord(position.toInt())
        is CoreException.BadChecksum -> CoreFailure.BadChecksum()
        is CoreException.WrongWordCount -> CoreFailure.WrongWordCount(count.toInt())
        is CoreException.InvalidEntropy -> CoreFailure.InvalidEntropy(len.toInt())
        is CoreException.InvalidAddress -> CoreFailure.InvalidAddress()
        is CoreException.BadAddressChecksum -> CoreFailure.BadAddressChecksum()
        is CoreException.WrongChainId -> CoreFailure.WrongChainId(chainId.toLong())
        is CoreException.RecipientIsToken -> CoreFailure.RecipientIsToken()
        is CoreException.ZeroAddress -> CoreFailure.ZeroAddress()
        is CoreException.FeeTooHigh -> CoreFailure.FeeTooHigh()
        is CoreException.SignedTxMismatch -> CoreFailure.SignedTxMismatch(field)
        is CoreException.UnknownToken -> CoreFailure.UnknownToken()
        is CoreException.Encoding -> CoreFailure.Encoding(msg)
        is CoreException.InsufficientFunds -> CoreFailure.InsufficientFunds()
        is CoreException.AmountTooSmall -> CoreFailure.AmountTooSmall()
        is CoreException.Random -> CoreFailure.Random()
        is CoreException.WrongKey -> CoreFailure.WrongKey()
        is CoreException.BadVault -> CoreFailure.BadVault()
        is CoreException.Internal -> CoreFailure.Internal()
    }
}
