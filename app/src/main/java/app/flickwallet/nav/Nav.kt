package app.flickwallet.nav

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.flickwallet.data.model.AssetId

import app.flickwallet.core.ChainKind
sealed interface Route {
    val secure: Boolean get() = false

    data object Welcome : Route
    data class SetPin(val purpose: SetPinPurpose) : Route { override val secure = true }

    enum class SetPinPurpose { CREATE, IMPORT, MIGRATE, CHANGE }
    data object Backup : Route { override val secure = true }
    data object CheckPhrase : Route { override val secure = true }
    data class Import(val rekey: Boolean = false) : Route { override val secure = true }
    data object ImportScan : Route
    data object PickAccount : Route
    data object Lock : Route { override val secure = true }
    data object Home : Route
    data class Asset(val asset: AssetId) : Route
    data object Activity : Route
    data class TxDetail(val id: Long) : Route
    data object Receive : Route
    data class Send(val asset: AssetId? = null, val to: String? = null, val amount: String? = null, val fixed: Boolean = false) : Route {
        internal var entry = Any()
    }
    data object Review : Route { override val secure = true }

    data object ChainReview : Route { override val secure = true }
    data object Outcome : Route
    data object Settings : Route
    data class PhraseView(val groupId: Long) : Route { override val secure = true }
    data object Assets : Route
    data class Wallet(val groupId: Long) : Route
    data object Endpoints : Route
    data class OwnEndpoint(val chain: ChainKind) : Route
    data object OwnBtcServer : Route

    data object AddWallet : Route
    data class Rename(val groupId: Long) : Route
    data class RenameAccount(val id: Long) : Route
    data object EditAccounts : Route
}

class Nav(start: Route) {
    val stack = mutableStateListOf(start)
    val top: Route get() = stack.last()
    var onChange: (() -> Unit)? = null

    val anySecure: Boolean get() = stack.any { it.secure }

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

    fun push(r: Route) {
        if (r == top) return
        val from = showing()
        stack += r
        changed(NavOp.PUSH, from)
    }

    fun back(): Boolean {
        if (stack.size <= 1) return false
        val from = showing()
        stack.removeAt(stack.lastIndex)
        changed(NavOp.POP, from)
        return true
    }

    fun replaceTop(r: Route) {
        val previous = top
        if (previous is Route.Send && r is Route.Send && previous.to != null &&
            r == previous.copy(to = null, amount = null)
        ) r.entry = previous.entry
        if (top::class == r::class) {
            stack[stack.lastIndex] = r
            lastOp = NavOp.REPLACE
            transition = if (transition.done) Transition(transition.id + 1, top, r, Motion.NONE) else transition.copy(to = r)
            onChange?.invoke()
            return
        }
        val from = if (!transition.done) transition.from ?: top else showing()
        stack[stack.lastIndex] = r
        changed(NavOp.REPLACE, from)
    }

    fun reset(r: Route) {
        val from = showing()
        stack.clear()
        stack += r
        changed(NavOp.RESET, from)
    }

    fun popTo(match: (Route) -> Boolean) {
        if (match(top)) return
        val from = showing()
        while (stack.size > 1 && !match(top)) stack.removeAt(stack.lastIndex)
        changed(NavOp.POP, from)
    }

    fun transitionDone(id: Int) {
        if (transition.id != id) return
        if (!transition.done) transition = transition.copy(done = true)
        if (transition.motion == Motion.SHRINK || transition.motion == Motion.CUT) (transition.from as? Route.TxDetail)?.let { RowOrigins.remove(it.id) }
    }

    private fun changed(op: NavOp, from: Route) {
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

enum class NavOp { PUSH, POP, REPLACE, RESET }

data class Transition(val id: Int, val from: Route?, val to: Route, val motion: Motion, val done: Boolean = true)

enum class Motion(val ms: Int) {
    CUT(0), NONE(0), GROW(250), SHRINK(150), AXIS_FORWARD(250), AXIS_BACK(200), FADE_IN(200), FADE_BACK(150);

    companion object {
        private val CUT_ROUTES = setOf(Route.Backup, Route.CheckPhrase)
        private fun cuts(r: Route) = r in CUT_ROUTES || r is Route.PhraseView || r is Route.Import || r == Route.Lock || r is Route.SetPin

        fun of(op: NavOp, from: Route, to: Route): Motion = when {
            cuts(from) || cuts(to) -> CUT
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
