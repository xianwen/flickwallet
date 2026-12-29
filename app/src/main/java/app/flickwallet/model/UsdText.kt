package app.flickwallet.model

import java.math.BigDecimal
import app.flickwallet.R
import app.flickwallet.data.format.Money

object UsdText {
    val symbol: String get() = AppText(R.string.usd_symbol)

    fun usd(value: BigDecimal): String = Money.usd(value, symbol)

    fun usdTotal(values: List<BigDecimal?>): String = Money.usdTotal(values, symbol)

    fun usdDetail(value: BigDecimal, stable: Boolean = false): String = Money.usdDetail(value, stable, symbol)
}
