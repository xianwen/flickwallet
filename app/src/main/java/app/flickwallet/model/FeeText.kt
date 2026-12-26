package app.flickwallet.model

import java.math.BigDecimal
import app.flickwallet.fee.FeeModel

object FeeText {
    fun dollars(v: BigDecimal): String = FeeModel.dollarsSpoken(v)
}
