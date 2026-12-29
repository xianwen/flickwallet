package app.flickwallet.data.chain.tron

import app.flickwallet.data.net.hostState
import app.flickwallet.data.protocol.TronProfile
import app.flickwallet.data.protocol.TronProtocol
import app.flickwallet.data.protocol.StoredPlan
import java.math.BigInteger
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import app.flickwallet.data.assembly.ReadInstallation
import app.flickwallet.sync.provider.Attempt
import app.flickwallet.sync.provider.FailureKind
import app.flickwallet.sync.provider.ProviderSession
import app.flickwallet.sync.provider.RouteUse
import app.flickwallet.core.CoreFailure
import app.flickwallet.core.CorePlan
import app.flickwallet.core.Network
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.model.TronNetwork
import app.flickwallet.data.net.HeadTracker
import app.flickwallet.data.net.NetFailure
import app.flickwallet.data.net.ProviderHealth
import app.flickwallet.data.net.ResumeGrace
import app.flickwallet.data.rpc.sleepAware
import app.flickwallet.data.rpc.Clock
import app.flickwallet.data.send.CheckedTx
import app.flickwallet.data.send.OwnSends
import app.flickwallet.data.send.Corroboration
import app.flickwallet.data.send.TxMoves
import app.flickwallet.data.send.TxVerdict
import app.flickwallet.data.send.corroborate
import app.flickwallet.data.store.BalanceRow
import app.flickwallet.data.store.Direction
import app.flickwallet.data.store.Store
import app.flickwallet.data.store.TxRow
import app.flickwallet.data.store.TxStatus
import app.flickwallet.data.store.WalletRepository
import app.flickwallet.data.sync.CommitTurn
import app.flickwallet.data.store.WalletRepository.TronSave

import app.flickwallet.core.ChainKind
import app.flickwallet.core.FlickCore
import app.flickwallet.data.assembly.KeySigner
import app.flickwallet.data.health.HostState
import app.flickwallet.data.sync.ReferencedBalance
import app.flickwallet.data.sync.StoredBalance
import app.flickwallet.data.net.HostLimiter
class TronProviders private constructor(val net: TronNetwork, apis: List<TronApi>, private val clock: Clock, installation: ReadInstallation, issue: (TronProviders) -> Issuer) {
    internal class Issuer private constructor(val owner: TronProviders) {
        companion object {
            fun open(net: TronNetwork, clock: Clock, installation: ReadInstallation, grace: ResumeGrace) =
                TronProviders(net, net.providers.map {
                    TronApi(TronHost(it, clock, health = ProviderHealth(clock.sleepAware(), grace)))
                }, clock, installation, ::Issuer)
        }
    }

    private val issuer = issue(this)
    private val apis = apis.toList()
    init { require(apis.isNotEmpty()) { "no Tron provider" } }

    private val heads = HeadTracker(MAX_AHEAD_BLOCKS, BLOCK_MS, clock, elapsedGrowth = true, health = { id -> this.apis.firstOrNull { it.host.id == id }?.host?.health })

    private val routes = installation.providers<TronApi, Store, TronBlock>(this.apis.map { it to it.control }, heads)
    private val store get() = routes.store

    internal fun bind(db: Store, currentKeys: Boolean) = routes.bind(db, currentKeys)

    private suspend fun initialize() = routes.initialize { db, keyed ->
        val now = clock.nowMs()
        val seed = db.anchors(keyed).mapNotNull { raw ->
            val n = raw.substringBefore(':').toLongOrNull() ?: return@mapNotNull null
            val time = raw.substringAfter(':', "").toLongOrNull() ?: return@mapNotNull null
            if (TronProtocol.sane(n, time) && time <= now + FUTURE_MS) StoredHead(n, time) else null
        }.maxWithOrNull(compareBy<StoredHead> { it.time }.thenBy { it.height })
        seed?.let { it.height to it.time }
    }

    private fun ranked() = routes.ranked()
    private fun candidates() = routes.candidates()
    private fun others(api: TronApi) = routes.others(api)
    private fun inUse() = routes.inUse()

    fun hosts(): List<HostState> = apis.map(::hostOf)

    suspend fun probe() = coroutineScope {
        apis.forEach { api -> launch {
            try { head(api, solid = false, foreground = true) } catch (_: NetFailure) { }
        } }
    }

    private class Invalidated(val failure: NetFailure) : Exception(failure)

    private suspend fun <T> first(block: suspend (Attempt<TronApi>) -> T) = first(RouteUse.READ, block)

    private suspend fun <T> first(use: RouteUse, block: suspend (Attempt<TronApi>) -> T) = routes.first(use, { failure ->
        when (failure) {
            is Invalidated -> throw failure.failure
            is NetFailure.RateLimited -> FailureKind.HOLD
            is NetFailure -> FailureKind.RETRY
            else -> FailureKind.PROPAGATE
        }
    }, { NetFailure.Unreachable(java.io.IOException("no Tron provider answered")) }, block)

    private suspend fun head(api: TronApi, solid: Boolean, foreground: Boolean = false) =
        routes.at(api) { Evidence.read(issuer, it, solid, foreground) }

    class Evidence private constructor(
        internal val owner: TronProviders, internal val stamp: ProviderSession.Observation<TronApi, TronBlock>,
        private val onStale: () -> Unit, private val proof: StoredHead? = null,
        private val review: ProviderSession.Review<TronApi, TronBlock>? = null,
        internal val wallet: TronSync.WalletRead? = null,
    ) {
        init { check(stamp.belongsTo(owner.routes)) }
        private val source = stamp.source
        private val block get() = stamp.answer
        val observedMs get() = stamp.wallMs
        val elapsedMs get() = stamp.elapsedMs
        val generation get() = stamp.generation
        internal val solid get() = !stamp.latest
        internal val hostId get() = source.host.id
        val number get() = block.number
        val id get() = block.id
        val timestampMs get() = block.timestampMs

        internal companion object {
            internal suspend fun read(issuer: Issuer, attempt: Attempt<TronApi>, solid: Boolean, foreground: Boolean = false,
                onStale: () -> Unit = {}): Evidence {
                val owner = issuer.owner
                owner.initialize()
                val api = attempt.peer
                val observation = owner.routes.start(api, latest = !solid)
                return admit(owner, observation, api.head(attempt, solid, foreground), solid, onStale)
            }

            private fun admit(owner: TronProviders, observation: ProviderSession.Request<TronApi, TronBlock>, block: TronBlock,
                solid: Boolean, onStale: () -> Unit) = with(owner) {
                val api = observation.source
                check(observation.latest == !solid)
                val stamp = routes.resolve(observation, block) { current, now ->
                    if (!TronProtocol.validHeader(block.number, block.id, block.timestampMs, now)) {
                        if (!solid) {
                            onStale()
                            if (!current) throw NetFailure.Malformed("invalid superseded observation")
                            demote(api, null)
                        }
                        refuse(api, "invalid block height, id or time")
                    }
                    val remaining = TronProtocol.remainingMs(block.timestampMs, now)
                    if (solid) checkLimit(api, block.number) else {
                        if (remaining < 0) stale(api, onStale, if (current) null else block)
                        if (!current && !permits(block.number)) {
                            onStale()
                            throw NetFailure.Malformed(HEAD_AHEAD)
                        }
                        if (!heads.offer(api.host.id, block.number)) {
                            if (current) demote(api, null)
                            onStale()
                            throw NetFailure.Malformed("$HEAD_AHEAD: ${block.number} from ${api.host.id}")
                        }
                    }
                    remaining
                }
                Evidence(owner, stamp, onStale)
            }
        }

        class Quote private constructor(
            val from: String,
            val to: String,
            val asset: AssetId,
            val balanceSun: Long,
            val usdt: BigInteger,
            val resources: TronResources,
            val params: TronChainParams,
            val recipientActivated: Boolean,
            val energyUsed: Long?,
            val head: TronProviders.Evidence,
            val nowMs: Long,
            internal val walletId: Long,
        ) {
            internal companion object {
                suspend fun read(issuer: Issuer, attempt: Attempt<TronApi>, read: TronSync.WalletRead, to: String, asset: AssetId): TronSendInputs {
                    val api = attempt.peer
                    val walletId = read.repo.walletId
                    val from = read.repo.address
                    val owner = issuer.owner
                    val head = Evidence.read(issuer, attempt, false, true)
                    val account = api.account(attempt, from, foreground = true)
                    val usdt = api.trc20Balance(attempt, from, owner.net.usdt, foreground = true)
                    val resources = api.resources(attempt, from, foreground = true)
                    val params = api.chainParams(attempt)
                    val recipient = api.account(attempt, to, foreground = true)
                    val energy = if (asset == AssetId.USDT_TRON && usdt.signum() > 0) api.estimateEnergy(attempt, from, owner.net.usdt, to, BigInteger.ONE) else null
                    val ref = try {
                        head.forReview(read)
                    } catch (e: NetFailure) {
                        if (head.generation != owner.heads.generation && !owner.permits(head.number)) throw Invalidated(e)
                        throw e
                    }
                    return Quote(from, to, asset, account.balanceSun, usdt, resources, params, recipient.activated, energy, ref, checkNotNull(ref.review).wallMs, walletId)
                }
            }
        }

        private suspend fun forReview(read: TronSync.WalletRead): Evidence {
            read.finishQuote(this)
            return reviewed(read)
        }

        private fun forReview() = reviewed(null)
        private fun reviewed(read: TronSync.WalletRead?) = Evidence(owner, stamp, onStale,
            review = owner.routes.review(stamp), wallet = read)

        internal fun authorize(plan: TronSendPlan, account: WalletRepository) = checkNotNull(review).authorize(
            stamp, KeySigner.Input(account, plan.network, plan.accountIndex, plan.core()),
            number, plan.expirationMs - plan.timestampMs, TronSendPlan.SIGN_MARGIN_MS,
        )

        internal fun matches(plan: TronSendPlan, now: Long): Boolean {
            val issued = review ?: return false
            val start = issued.wallMs
            val window = TronProtocol.window(FlickCore.tronLimits().maxValidityMs)
            return plan.timestampMs == start && plan.expirationMs == start + window &&
                issued.validAt(stamp, now, window, TronSendPlan.SIGN_MARGIN_MS)
        }

        suspend fun awaitReload(beforeMs: Long) {
            val start = owner.clock.elapsedMs()
            while (true) {
                val wait = maxOf(30_000 - (owner.clock.elapsedMs() - start), remainingMs() - beforeMs)
                if (wait <= 0) return
                kotlinx.coroutines.delay(minOf(wait, 1_000L))
            }
        }

        fun remainingMs() = checkNotNull(review).remaining(TronSendPlan.VALIDITY_MS)

        internal suspend fun witnessed(previous: StoredHead?): Evidence {
            val prior = owner.verifiedRollback(previous, block, source) ?: return this
            return Evidence(owner, stamp, onStale, prior)
        }

        internal fun resolve(previous: Long?, readAt: Long?, meta: () -> String?): TronSave = with(owner) {
            if (previous == null || previous <= number) return TronSave.WRITTEN
            if (proof != null && stamp.current() && previous == proof.height &&
                (!proof.legacy || readAt == proof.time) && meta() == (if (proof.legacy) null else "$previous:${proof.time}")) return TronSave.MATCHED_ROLLBACK
            if (TronProtocol.near(previous, number)) return TronSave.NEAR
            demote(source, block)
            onStale()
            throw NetFailure.Malformed("Tron head behind stored balance")
        }

        internal fun correction(write: Balance, turn: CommitTurn, revision: Long): CommitTurn.Correction? =
            proof?.let { turn.correction(write, it.height, revision) }

        internal fun requireLatest() = with(owner) {
            check(!solid)
            if (stamp.expired()) stale(source, onStale, block)
            if (!permits(number)) {
                onStale()
                synchronized(heads) {
                    if (routes.demote(source, block)) {
                        refuse(source, "block $number ahead of the network")
                    }
                }
                throw NetFailure.Malformed(HEAD_AHEAD)
            }
        }
    }

    private fun demote(api: TronApi, observation: TronBlock?) = routes.demote(api, observation)

    private fun stale(api: TronApi, notify: () -> Unit, observation: TronBlock? = null): Nothing {
        demote(api, observation)
        notify()
        throw NetFailure.Malformed("stale Tron head")
    }

    private fun permits(height: Long) = height <= (heads.limit() ?: Long.MAX_VALUE)

    private fun checkLimit(api: TronApi, height: Long) {
        if (!permits(height)) refuse(api, "block $height ahead of the network")
    }

    internal fun canSign(plan: TronSendPlan, nowMs: Long): Boolean = with(plan) {
        val ref = reference ?: return false
        ref.owner === this@TronProviders && !ref.solid && ref.number == refBlockNum && ref.id == refBlockId &&
            ref.wallet?.order?.current() != false && ref.matches(plan, maxOf(nowMs, clock.nowMs())) && permits(ref.number)
    }

    private sealed interface Seen {
        data class In(val info: TronTxInfo, val solid: Boolean) : Seen
        data class Gone(val solid: TronProviders.Evidence) : Seen
        data object NotYet : Seen
    }

    private suspend fun look(api: TronApi, txid: String, expirationMs: Long?): Seen? = try {
        routes.at(api) { attempt ->
            val solidHead = if (expirationMs != null) Evidence.read(issuer, attempt, solid = true) else null
            val solid = api.txInfo(attempt, txid, solid = true)
            val latest = if (solid == null) api.txInfo(attempt, txid, solid = false) else null
            when {
                solid != null -> Seen.In(solid, true)
                latest != null -> Seen.In(latest, false)
                solidHead != null && pastExpiry(solidHead, expirationMs!!) -> Seen.Gone(solidHead)
                else -> Seen.NotYet
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: NetFailure) {
        null
    }

    internal class StoredSend private constructor(val plan: String, val checked: CheckedTx, val expiration: Long) {
        companion object {
            suspend fun read(owner: TronProviders, repo: WalletRepository, row: TxRow): StoredSend? {
                val text = repo.meta(WalletRepository.TRON_PLAN_PREFIX + row.hash) ?: return null
                val (plan, tx) = owner.verified(repo, row, text)
                return StoredSend(text, tx, plan.expirationMs)
            }
        }
    }

    private suspend fun verified(repo: WalletRepository, row: TxRow, text: String): Pair<CorePlan.Tron, CheckedTx> {
        if (row.direction != Direction.OUT || row.logIndex != -1L || row.asset.chain != ChainKind.TRON) throw CoreFailure.SignedTxMismatch("row")
        val raw = row.raw ?: throw CoreFailure.SignedTxMismatch("raw")
        val (plan, network) = TronPlanText.decode(text) ?: throw CoreFailure.SignedTxMismatch("plan")
        if (network != net.network) throw CoreFailure.SignedTxMismatch("network")
        if (plan.from != repo.address) throw CoreFailure.SignedTxMismatch("account")
        return plan to Destination.verify(issuer, repo, plan, row.hash, raw)
    }

    internal suspend fun pending(read: TronSync.WalletRead, row: TxRow): TxVerdict? {
        val repo = read.repo
        val txid = row.hash
        val send = if (row.status in TxMoves.EXPIRE_FROM) runCatching { StoredSend.read(this, repo, row) }.getOrNull() else null
        val expiration = send?.expiration
        initialize()
        for (api in candidates()) {
            return when (val seen = look(api, txid, expiration) ?: continue) {
                is Seen.In -> if (seen.info.ok) seen.verdict() else corroborated(repo, api, txid, send, seen)
                is Seen.Gone -> corroborated(repo, api, txid, send, seen)
                Seen.NotYet -> TxVerdict.Unknown
            }
        }
        return null
    }

    private fun Seen.In.verdict() =
        TxVerdict.Included(info.blockNumber, info.ok, BigInteger.valueOf(info.feeSun), info.error, final = solid, timeMs = info.blockTimeMs)

    private suspend fun corroborated(repo: WalletRepository, first: TronApi, txid: String, send: StoredSend?, s: Seen): TxVerdict? {
        val expiration = send?.expiration
        fun negative(x: Seen) = when (x) {
            is Seen.In -> !x.info.ok && s is Seen.In
            is Seen.Gone -> s is Seen.Gone
            Seen.NotYet -> false
        }
        return when (val c = corroborate(TronSync.NEGATIVE_NEEDS, s, others(first), { look(it, txid, expiration) }, ::negative)) {
            is Corroboration.Agreed -> when (s) {
                is Seen.In -> s.verdict()
                is Seen.Gone -> Expiry.corroborated(issuer, repo, txid, checkNotNull(send), c.answers.filterIsInstance<Seen.Gone>().map { it.solid })
                Seen.NotYet -> null
            }
            is Corroboration.Contradicted -> (c.answer as? Seen.In)?.takeIf { it.info.ok }?.verdict()
            Corroboration.Short -> null
        }
    }

    private fun pastExpiry(head: Evidence, expiration: Long) =
        head.owner === this && head.solid && TronProtocol.pastExpiry(head.timestampMs, expiration)

    internal class Expiry private constructor(
        private val repo: WalletRepository, val txid: String, val send: StoredSend, val witnesses: List<Evidence>, val highest: Evidence,
        private val proof: ProviderSession.Expiry<TronApi, TronBlock, WalletRepository>,
    ) : TxVerdict.Expired(highest.number, highest.timestampMs) {
        companion object {
            fun corroborated(issuer: Issuer, repo: WalletRepository, txid: String, send: StoredSend, witnesses: List<Evidence>): Expiry {
                val expiration = send.expiration
                val owner = issuer.owner
                require(witnesses.all { owner.pastExpiry(it, expiration) })
                require(witnesses.distinctBy { it.hostId }.size >= minOf(TronSync.NEGATIVE_NEEDS, owner.apis.size))
                require(send.checked.hash == txid)
                val proof = owner.routes.expiry(repo, txid, witnesses.map { it.stamp }, TronSync.NEGATIVE_NEEDS) { it.number }
                return Expiry(repo, txid, send, java.util.List.copyOf(witnesses), witnesses.maxBy { it.number }, proof)
            }
        }

        fun permitted(owner: TronProviders, id: String) = proof.permits(owner.routes, id)
        fun consume(target: WalletRepository) = proof.consume(highest.owner.routes, target, txid)

        suspend fun commit() {
            val owner = highest.owner
            kotlinx.coroutines.withContext(checkNotNull(owner.store).dispatcher) {
                if (!owner.validExpiry(txid, this@Expiry)) return@withContext
                repo.applyTronExpiry(this@Expiry, owner.clock.nowMs())
            }
        }
    }

    internal fun validExpiry(txid: String, verdict: TxVerdict.Expired) =
        verdict is Expiry && verdict.permitted(this, txid) && verdict.witnesses.all { pastExpiry(it, verdict.send.expiration) }

    internal class Destination private constructor(private val issuer: Issuer, private val repo: WalletRepository) {
        fun target(session: TronProviders): WalletRepository {
            if (issuer.owner !== session) throw CoreFailure.SignedTxMismatch("network")
            return repo
        }

        companion object {
            fun verify(issuer: Issuer, repo: WalletRepository, plan: CorePlan.Tron, id: String, raw: ByteArray) =
                CheckedTx.verified(issuer.owner.net.network, plan, id, raw, Destination(issuer, repo))
        }
    }

    internal fun ownSends(repo: WalletRepository): OwnSends<*> = OwnSends(repo, TronOwn(repo), clock::nowMs)

    private inner class TronOwn(private val repo: WalletRepository) : OwnSends.Chain<Peer> {
        override val planPrefix = WalletRepository.TRON_PLAN_PREFIX
        override val unplannedRows = false
        override val negativeNeeds = TronSync.NEGATIVE_NEEDS

        override suspend fun verify(row: TxRow, planText: String) = this@TronProviders.verified(repo, row, planText).second

        override suspend fun sendFirst(tx: CheckedTx): OwnSends.First<Peer>? =
            broadcastFirst(tx)?.let { (response, peers) -> OwnSends.First(answer(response)) { peers } }

        override suspend fun sendTo(provider: Peer, tx: CheckedTx) = provider.send()?.let(::answer)

        private fun answer(a: TronBroadcast): OwnSends.Answer = when (a) {
            is TronBroadcast.Accepted -> OwnSends.Answer.Taken
            is TronBroadcast.Refused -> if (a.alreadyKnown) OwnSends.Answer.Taken else OwnSends.Answer.Refused(a.final, "${a.code}: ${a.message}".take(200))
        }
    }

    private class Peer private constructor(private val owner: TronProviders, private val api: TronApi, private val tx: CheckedTx) {
        suspend fun send(): TronBroadcast? = try { owner.routes.at(api) { api.broadcast(it, tx) } } catch (_: NetFailure) { null }

        companion object {
            suspend fun first(owner: TronProviders, tx: CheckedTx) = owner.candidates().firstNotNullOfOrNull { api ->
                Peer(owner, api, tx).send()?.let { result -> result to owner.others(api).map { Peer(owner, it, tx) } }
            }
        }
    }

    private suspend fun broadcastFirst(tx: CheckedTx) = Peer.first(this, tx)

    internal class StoredHead(val height: Long, val time: Long, val legacy: Boolean = false)

    private suspend fun storedHead(repo: WalletRepository): StoredHead? {
        val meta = repo.meta(WalletRepository.META_TRON_HEAD)
        val height = meta?.substringBefore(':')?.toLongOrNull()
        val time = meta?.substringAfter(':')?.toLongOrNull()
        if (height != null && time != null && TronProtocol.sane(height, time)) {
            return StoredHead(height, time)
        }
        val row = repo.balances().values.filter { it.asset == AssetId.TRX || it.asset == AssetId.USDT_TRON }
            .maxWithOrNull(compareBy<BalanceRow> { it.block }.thenBy { it.readAt }) ?: return null
        return StoredHead(row.block ?: return null, row.readAt, legacy = true)
    }

    private suspend fun verifiedRollback(previous: StoredHead?, head: TronBlock, source: TronApi): StoredHead? {
        val height = previous?.height ?: return null
        if (head.number >= height || head.timestampMs <= previous.time) return null
        if (previous.legacy && height - head.number <= FUTURE_MS / BLOCK_MS &&
            head.timestampMs <= previous.time + FUTURE_MS) return null
        val matched = routes.witness(source) { attempt ->
            try {
                attempt.peer.headerAt(attempt, head.number) == head
            } catch (_: NetFailure) {
                false
            }
        }
        return previous.takeIf { matched }
    }

    internal class Correction private constructor(private val receipt: CommitTurn.Correction) {
        internal fun applyTo(window: HeadTracker) = receipt.applyTo(window)

        companion object {
            suspend fun commit(write: Balance, turn: CommitTurn): WalletRepository.BalanceCommit {
                val committed = WalletRepository.commitTron(write, turn)
                val saved = committed.status
                val head = write.evidence
                if (saved == TronSave.MATCHED_ROLLBACK) {
                    val correction = checkNotNull(head.correction(write, turn, committed.revision))
                    head.owner.heads.correctAfterRollback(Correction(correction))
                }
                return committed
            }
        }
    }

    internal class Balance private constructor(
        internal val read: TronSync.WalletRead, private val address: String, internal val evidence: Evidence, val account: TronAccount,
        private val usdt: BigInteger, val resources: TronResources?, private val now: Long,
    ) : ReferencedBalance, StoredBalance {
        override val reference get() = evidence.stamp
        override val order get() = read.order
        override val walletId get() = repo.walletId
        override val height get() = number
        val repo get() = read.repo
        val number get() = evidence.number
        internal fun rows(): List<BalanceRow> {
            check(repo.address == address)
            return listOf(BalanceRow(AssetId.TRX, BigInteger.valueOf(account.balanceSun), number, now),
                BalanceRow(AssetId.USDT_TRON, usdt, number, now))
        }

        override suspend fun save(turn: CommitTurn) { Correction.commit(this, turn) }

        companion object {
            suspend fun read(issuer: Issuer, read: TronSync.WalletRead, attempt: Attempt<TronApi>, stale: () -> Unit): Balance {
                val source = attempt.peer
                val owner = issuer.owner
                val repo = read.repo
                check(repo.belongsTo(owner.store))
                val address = repo.address
                val previous = owner.storedHead(repo)
                val admission = Evidence.read(issuer, attempt, false, onStale = stale)
                val account = source.account(attempt, address)
                val usdt = source.trc20Balance(attempt, address, owner.net.usdt)
                val resources = try { source.resources(attempt, address) } catch (_: NetFailure) { null }
                return Balance(read, address, admission.witnessed(previous), account, usdt, resources, owner.clock.nowMs())
            }
        }
    }

    internal suspend fun balance(read: TronSync.WalletRead, stale: () -> Unit, apply: suspend (Balance) -> Long?): Long? {
        initialize()
        return first { apply(Balance.read(issuer, read, it, stale)) }.second
    }

    internal suspend fun quote(read: TronSync.WalletRead, to: String, asset: AssetId) =
        first { Evidence.Quote.read(issuer, it, read, to, asset) }.second

    internal val hasHistory get() = routes.hasPages()

    internal suspend fun page(tron: String, cursor: String?, token: Boolean) =
        first(RouteUse.PAGES) {
            if (token) it.peer.trc20Transfers(it, tron, net.usdt, cursor) else it.peer.trxTransfers(it, tron, cursor)
        }.second

    internal suspend fun newest(tron: String, token: Boolean) =
        first(RouteUse.PAGES) {
            if (token) it.peer.trc20Transfers(it, tron, net.usdt, null, unsolidified = true) else it.peer.trxTransfers(it, tron, null, unsolidified = true)
        }.second

    internal suspend fun solidTimeMs(): Long = first { Evidence.read(issuer, it, solid = true).timestampMs }.second

    internal suspend fun fee(txid: String) = first {
        it.peer.txInfo(it, txid, solid = true, foreground = true) ?: it.peer.txInfo(it, txid, solid = false, foreground = true)
    }.second

    internal suspend fun signer(txid: String, foreground: () -> Boolean) =
        first { it.peer.txCall(it, txid, foreground) }.second

    private fun refuse(api: TronApi, why: String): Nothing {
        api.host.health.onRefused(why)
        throw NetFailure.Malformed("$HEAD_AHEAD: $why from ${api.host.id}")
    }

    fun onNetworkBack() = apis.forEach { it.host.health.reset() }

    companion object {
        const val BLOCK_MS = TronProfile.BLOCK_MS
        const val MAX_AHEAD_BLOCKS = TronProfile.MAX_AHEAD_BLOCKS
        const val FUTURE_MS = TronProfile.FUTURE_MS
        const val HEAD_AHEAD = "head ahead of the network"

        internal fun of(net: TronNetwork, clock: Clock, installation: ReadInstallation, grace: ResumeGrace = ResumeGrace(clock::elapsedMs)): TronProviders =
            Issuer.open(net, clock, installation, grace)

        fun hostOf(api: TronApi): HostState {
            val h = api.host
            val roles = if (h.provider.historyUrl != null) HostState.BOTH else HostState.READ
            return h.health.hostState(h.provider.host, roles, limited = h.limiter.holdWhy == HostLimiter.Hold.RATE_LIMIT)
        }
    }
}

object TronPlanText {
    fun encode(p: CorePlan.Tron, network: Network): String =
        StoredPlan(network.name, p.from, p.to, p.amount, p.token, p.feeLimitSun, p.refBlockNum, p.refBlockId,
            p.timestampMs, p.expirationMs).encode()

    fun decode(text: String): Pair<CorePlan.Tron, Network>? = runCatching {
        val p = StoredPlan.decode(text) ?: return null
        val network = Network.entries.firstOrNull { it.name == p.network } ?: return null
        CorePlan.Tron(p.from, p.to, p.amount, p.token, p.feeLimitSun, p.refBlockNum, p.refBlockId,
            p.timestampMs, p.expirationMs) to network
    }.getOrNull()
}
