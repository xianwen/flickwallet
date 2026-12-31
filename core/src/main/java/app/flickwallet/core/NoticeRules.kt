package app.flickwallet.core

import app.flickwallet.core.rust.NoticeEvent as RNoticeEvent
import app.flickwallet.core.rust.NoticeScreen as RNoticeScreen
import app.flickwallet.core.rust.SystemAction as RSystemAction
import app.flickwallet.core.rust.noticeIdentity as rNoticeIdentity
import app.flickwallet.core.rust.noticeRoute as rNoticeRoute
import app.flickwallet.core.rust.noticeSnackCount as rNoticeSnackCount

object NoticeRules {
    enum class Event { ARRIVED, CONFIRMED, GONE }

    enum class Screen { BACKGROUND, VISIBLE, LOCKED }

    enum class System { NOTHING, POST, UPDATE_IN_PLACE, CANCEL }

    data class Route(val system: System, val snack: Boolean)

    fun route(event: Event, screen: Screen, allowed: Boolean): Route {
        val r = rNoticeRoute(
            when (event) {
                Event.ARRIVED -> RNoticeEvent.ARRIVED
                Event.CONFIRMED -> RNoticeEvent.CONFIRMED
                Event.GONE -> RNoticeEvent.GONE
            },
            when (screen) {
                Screen.BACKGROUND -> RNoticeScreen.BACKGROUND
                Screen.VISIBLE -> RNoticeScreen.VISIBLE
                Screen.LOCKED -> RNoticeScreen.LOCKED
            },
            allowed,
        )
        val system = when (r.system) {
            RSystemAction.NOTHING -> System.NOTHING
            RSystemAction.POST -> System.POST
            RSystemAction.UPDATE_IN_PLACE -> System.UPDATE_IN_PLACE
            RSystemAction.CANCEL -> System.CANCEL
        }
        return Route(system, r.snack)
    }

    fun snackCount(showing: Int, arrived: Int): Int {
        require(showing >= 0 && arrived >= 0) { "counts are never negative" }
        return rNoticeSnackCount(showing.toUInt(), arrived.toUInt()).coerceAtMost(Int.MAX_VALUE.toUInt()).toInt()
    }

    fun identity(accountName: String?, concealed: Boolean): String? = rNoticeIdentity(accountName, concealed)
}
