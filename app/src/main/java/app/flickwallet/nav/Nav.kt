package app.flickwallet.nav

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.TextFieldValue
import app.flickwallet.data.model.AssetId

import app.flickwallet.core.ChainKind
enum class Secrecy { NONE, SECURE, PHRASE_ENTRY, PHRASE_REVEAL }

sealed interface Route {
    val secrecy: Secrecy get() = Secrecy.NONE

    val secure: Boolean get() = secrecy != Secrecy.NONE

    val phrase: Boolean get() = secrecy >= Secrecy.PHRASE_ENTRY

    val cut: Boolean get() = phrase || this is SetPin

    data object Welcome : Route
    data class SetPin(val purpose: SetPinPurpose) : Route { override val secrecy = Secrecy.SECURE }

    enum class SetPinPurpose { CREATE, IMPORT, MIGRATE, CHANGE, WATCH }

    enum class BackupEnd { HOME, RECEIVE }

    data class Backup(val end: BackupEnd) : Route { override val secrecy = Secrecy.PHRASE_REVEAL }

    data class CheckPhrase(val end: BackupEnd) : Route { override val secrecy = Secrecy.PHRASE_REVEAL }
    data object Import : Route { override val secrecy = Secrecy.PHRASE_ENTRY }
    data object Rekey : Route { override val secrecy = Secrecy.PHRASE_ENTRY }
    data class Work(val kind: WorkKind) : Route { override val secrecy = Secrecy.SECURE }
    enum class WorkKind { IMPORT, ADD_ACCOUNT, REKEY }
    data object ImportConfirm : Route
    data object Home : Route
    data class Asset(val asset: AssetId) : Route
    data object Activity : Route
    data class TxDetail(val id: Long) : Route
    data object Receive : Route
    data object BtcAddresses : Route
    data class Send(val asset: AssetId? = null, val to: String? = null, val amount: String? = null, val fixed: Boolean = false, val token: AssetId? = null, val chain: app.flickwallet.core.ChainKind? = null) : Route {
        internal var entry = Any()
    }
    data object Review : Route { override val secrecy = Secrecy.SECURE }

    data object ChainReview : Route { override val secrecy = Secrecy.SECURE }
    data object Outcome : Route
    data object Settings : Route
    data class PhraseView(val groupId: Long) : Route { override val secrecy = Secrecy.PHRASE_REVEAL }
    data object Assets : Route
    data class Wallet(val groupId: Long) : Route
    data object Endpoints : Route
    data object Debug : Route
    data class OwnEndpoint(val chain: ChainKind) : Route
    data object OwnBtcServer : Route

    data class Rename(val groupId: Long) : Route
    data object EditAccounts : Route
    data object AddWallet : Route
    data class NameWallet(val first: Boolean) : Route
    data class AddWatch(val first: Boolean) : Route { override val secrecy = Secrecy.SECURE }
    data class NameWatch(val first: Boolean) : Route
}

class Nav(start: Route) {
    private var entries: List<Route> by mutableStateOf(listOf(start), referentialEqualityPolicy())

    val stack: List<Route> get() = entries

    val top: Route get() = entries.last()

    private fun publish(next: List<Route>) {
        check(next.isNotEmpty()) { "the stack is never empty" }
        entries = next
    }
    var onChange: (() -> Unit)? = null

    var secrets: SecretScope? by mutableStateOf(if (start.phrase) SecretScope() else null)
        private set

    fun commit(next: Route): String? {
        require(!next.phrase) { "a commit leaves phrase UI" }
        if (top.secrecy != Secrecy.PHRASE_ENTRY) return null
        val text = secrets?.draft?.text.orEmpty()
        replaceTop(next)
        return text
    }

    private var entering = false

    private fun checkEntry(r: Route) = require(!r.phrase || entering) { "a phrase route is entered only through Nav.enterPhrase: $r" }

    internal fun enterPhrase(r: Route, replace: Boolean = false) {
        require(r.phrase) { "not a phrase route: $r" }
        entering = true
        try {
            if (replace) replaceTop(r) else push(r)
        } finally {
            entering = false
        }
    }

    fun dropSecrets() {
        secrets?.clear()
    }

    fun guardOverlay() {
        if (secrets?.empty == false) {
            app.flickwallet.screens.secret.SecretProbe.violations.incrementAndGet()
            dropSecrets()
        }
    }

    val anySecure: Boolean get() = entries.any { it.secure }

    var lastOp: NavOp = NavOp.RESET
        private set

    var transition by mutableStateOf(Transition(0, null, start, Motion.CUT))
        private set

    var animationsOn: () -> Boolean = { true }

    private var drawnId = -1

    fun drawn(id: Int) {
        if (id > drawnId) drawnId = id
    }

    private fun showing(): Route = if (drawnId >= 0 && transition.id > drawnId) transition.from ?: top else top

    fun settle() {
        drawn(transition.id)
        transitionDone(transition.id)
    }

    val idle: Boolean get() = transition.done || transition.motion.ms == 0

    internal fun speedUpAction(id: Long, start: () -> Unit): () -> Unit {
        val visit = transition.id
        return {
            if (transition.id == visit && top == Route.TxDetail(id)) {
                push(Route.Review)
                start()
            }
        }
    }

    fun push(r: Route) {
        checkEntry(r)
        if (r == top) return
        val from = showing()
        changed(NavOp.PUSH, from, entries + r)
    }

    fun back(): Boolean {
        val now = entries
        if (now.size <= 1) return false
        val from = showing()
        changed(NavOp.POP, from, now.dropLast(1))
        return true
    }

    fun replaceTop(r: Route) {
        checkEntry(r)
        val previous = top
        if (previous is Route.Send && r is Route.Send && previous.to != null &&
            r == previous.copy(to = null, amount = null)
        ) r.entry = previous.entry
        if (top::class == r::class) {
            publish(entries.dropLast(1) + r)
            lastOp = NavOp.REPLACE
            transition = if (transition.done) Transition(transition.id + 1, top, r, Motion.NONE) else transition.copy(to = r)
            onChange?.invoke()
            return
        }
        val from = if (!transition.done) transition.from ?: top else showing()
        changed(NavOp.REPLACE, from, entries.dropLast(1) + r)
    }

    fun reset(r: Route) {
        require(!r.phrase) { "a reset never lands on a phrase route" }
        val from = showing()
        changed(NavOp.RESET, from, listOf(r))
    }

    fun popTo(match: (Route) -> Boolean) {
        if (match(top)) return
        val from = showing()
        var next = entries
        while (next.size > 1 && !match(next.last())) next = next.dropLast(1)
        changed(NavOp.POP, from, next)
    }

    fun transitionDone(id: Int) {
        if (transition.id != id) return
        if (!transition.done) transition = transition.copy(done = true)
        if (transition.motion == Motion.SHRINK || transition.motion == Motion.CUT) (transition.from as? Route.TxDetail)?.let { RowOrigins.remove(it.id) }
    }

    private fun changed(op: NavOp, from: Route, next: List<Route>) {
        publish(if (!next.last().phrase && next.any { it.phrase }) next.filterNot { it.phrase } else next)
        if (entries.none { it.phrase }) {
            secrets?.detach()
            secrets = null
        } else if (secrets == null) {
            secrets = SecretScope()
        }
        lastOp = op
        val motion = Motion.of(op, from, top).let { if (it.ms > 0 && !animationsOn()) Motion.CUT else it }
        transition = Transition(transition.id + 1, from, top, motion, done = motion.ms == 0)
        onChange?.invoke()
    }
}

fun secureFlag(nav: Nav, locked: Boolean, allowScreenshots: Boolean, idle: Boolean): Boolean? {
    val t = nav.transition
    val moving = !t.done && t.motion.ms > 0
    val secure = (nav.anySecure || locked || (moving && (t.from?.secure == true || t.to.secure))) && !allowScreenshots
    return if (secure) true else if (idle) false else null
}

class SecretScope internal constructor() {
    private var detached = false
    private var draftState by mutableStateOf(TextFieldValue(""))
    private var wordsState by mutableStateOf(emptyList<String>())

    var draft: TextFieldValue
        get() = draftState
        set(v) { if (!detached) draftState = v }

    val words: List<String> get() = wordsState

    val empty: Boolean get() = draftState.text.isEmpty() && wordsState.isEmpty()

    fun show(words: List<String>) {
        if (!detached) wordsState = words
    }

    fun clear() {
        draftState = TextFieldValue("")
        wordsState = emptyList()
    }

    internal fun detach() {
        clear()
        detached = true
    }
}

enum class NavOp { PUSH, POP, REPLACE, RESET }

data class Transition(val id: Int, val from: Route?, val to: Route, val motion: Motion, val done: Boolean = true)

enum class Motion(val ms: Int) {
    CUT(0), NONE(0), GROW(250), SHRINK(150), AXIS_FORWARD(250), AXIS_BACK(200), FADE_IN(200), FADE_BACK(150);

    companion object {
        fun of(op: NavOp, from: Route, to: Route): Motion = when {
            from.cut || to.cut -> CUT
            op == NavOp.RESET -> CUT
            op == NavOp.REPLACE && from::class == to::class -> NONE
            op == NavOp.REPLACE -> AXIS_FORWARD
            op == NavOp.PUSH && to is Route.TxDetail -> GROW
            op == NavOp.POP && from is Route.TxDetail -> SHRINK
            op == NavOp.PUSH && to == Route.Settings -> FADE_IN
            op == NavOp.POP && from == Route.Settings -> FADE_BACK
            op == NavOp.PUSH -> AXIS_FORWARD
            else -> AXIS_BACK
        }
    }
}

fun routeKey(r: Route): String = if (r is Route.Send) "send" else r.toString()

data class StartState(val route: Route, val locked: Boolean) {
    companion object {
        fun decide(hasWallet: Boolean?, lockOff: Boolean?, keysPending: Boolean = false, vaultExists: () -> Boolean): StartState {
            val wallet = hasWallet ?: vaultExists()
            return StartState(if (wallet) Route.Home else Route.Welcome, wallet && (lockOff != true || keysPending))
        }
    }
}
