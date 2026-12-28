package app.flickwallet.model

import app.flickwallet.data.store.WalletRules

object InlineRename {
    sealed interface Target {
        data class Account(val id: Long) : Target
        data class Wallet(val groupId: Long) : Target
    }

    enum class Line { ADDRESS, TAKEN, MAX }

    enum class Outcome { SAVE, CLOSE, STAY }

    fun accepts(text: String): Boolean = text.trim().length <= WalletRules.MAX_NAME

    fun check(text: String, others: Collection<String>): WalletRules.NameCheck = WalletRules.checkName(text, others)

    fun unchanged(text: String, own: String): Boolean = text.trim() == own.trim()

    fun saveOn(text: String, own: String, others: Collection<String>): Boolean =
        !unchanged(text, own) && check(text, others) == WalletRules.NameCheck.Ok

    fun taken(text: String, others: Collection<String>): Boolean = check(text, others) is WalletRules.NameCheck.Taken

    fun line(takenShown: Boolean, overLimit: Boolean): Line = when {
        takenShown -> Line.TAKEN
        overLimit -> Line.MAX
        else -> Line.ADDRESS
    }

    fun onDone(text: String, own: String, others: Collection<String>): Outcome = when {
        saveOn(text, own, others) -> Outcome.SAVE
        unchanged(text, own) -> Outcome.CLOSE
        else -> Outcome.STAY
    }

    fun onOutside(text: String, own: String, others: Collection<String>): Outcome =
        if (saveOn(text, own, others)) Outcome.SAVE else Outcome.CLOSE
}
