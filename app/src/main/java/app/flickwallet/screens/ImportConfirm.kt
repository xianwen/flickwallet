package app.flickwallet.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.flickwallet.ui.LocalLeaving
import app.flickwallet.R
import app.flickwallet.data.eth.ScannedAccount
import app.flickwallet.data.format.Money
import app.flickwallet.data.model.AssetId
import app.flickwallet.data.store.WalletRules
import app.flickwallet.model.AppModel
import app.flickwallet.model.WalletOnboarding
import app.flickwallet.nav.Nav
import app.flickwallet.nav.Route
import app.flickwallet.ui.Divider
import app.flickwallet.ui.Heading
import app.flickwallet.ui.PrimaryButton
import app.flickwallet.ui.Screen
import app.flickwallet.ui.Section
import app.flickwallet.ui.Shapes
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.colors
import app.flickwallet.ui.shortAddress

object ImportConfirmTags {
    const val LIST = "import-confirm-list"
    const val DONE = "import-confirm-done"
    const val MESSAGE = "import-confirm-message"

    fun row(i: Int) = "import-confirm-row-$i"
}

@Composable
fun ImportConfirmScreen(nav: Nav, model: AppModel) {
    val plan by model.importPlan.collectAsStateWithLifecycle()
    val step by model.importStep.collectAsStateWithLifecycle()
    val committing = step == WalletOnboarding.ImportStep.Committing
    var leaving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    var failure by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(step) {
        when (val st = step) {
            WalletOnboarding.ImportStep.Refused -> {
                model.consumeImportStep(st)
                nav.back()
            }
            is WalletOnboarding.ImportStep.Failed -> {
                failure = st.message
                model.consumeImportStep(st)
            }
            WalletOnboarding.ImportStep.Committing -> failure = null
            else -> Unit
        }
    }

    fun leave() {
        if (committing || leaving) return
        leaving = true
        scope.launch(NonCancellable) {
            try {
                when (val l = model.leaveImport()) {
                    is WalletOnboarding.Leave.Opened -> Unit
                    is WalletOnboarding.Leave.Abandoned -> withContext(Dispatchers.Main) {
                        if (l.first) {
                            model.forgetPastedPhrase()
                            nav.popTo { it == Route.Welcome }
                        } else if (nav.top == Route.ImportConfirm) {
                            nav.back()
                        }
                    }
                }
            } catch (e: Throwable) {
                leaving = false
                throw e
            }
        }
    }

    val accounts = plan?.accounts
    if (accounts == null) {
        val exiting = leaving || LocalLeaving.current
        if (!exiting && step == null) {
            LaunchedEffect(Unit) { if (nav.top == Route.ImportConfirm) nav.back() }
        }
        return
    }

    val title = stringResource(R.string.import_confirm_title, accounts.size)
    Screen(
        pane = title,
        onBack = { leave() },
        bottom = {
            Column(Modifier.fillMaxWidth().padding(horizontal = Shapes.gutter, vertical = 16.dp)) {
                failure?.let { Txt(it, T.uiRegular, colors.danger, Modifier.padding(bottom = 12.dp).testTag(ImportConfirmTags.MESSAGE)) }
                PrimaryButton(
                    stringResource(R.string.action_done), { if (!committing && !leaving) model.startCommit() },
                    Modifier.fillMaxWidth().testTag(ImportConfirmTags.DONE), enabled = !committing && !leaving,
                )
            }
        },
    ) {
        Section {
            Heading(title)
        }
        Column(Modifier.fillMaxWidth().padding(top = 12.dp).testTag(ImportConfirmTags.LIST)) {
            accounts.forEachIndexed { i, a ->
                if (i > 0) Divider()
                ConfirmRow(a)
            }
        }
    }
}

@Composable
private fun ConfirmRow(a: ScannedAccount) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 73.dp).testTag(ImportConfirmTags.row(a.index))
            .semantics(mergeDescendants = true) { }
            .padding(horizontal = Shapes.gutter, vertical = 12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(Modifier.weight(1f)) {
            Txt(WalletRules.poolAccountName(a.index, emptyList()), T.body, maxLines = 1)
            Txt(shortAddress(a.address).replace("…", "…​"), T.uiRegular, colors.ink2)
        }
        Spacer(Modifier.width(12.dp))
        Txt(amountOf(a), T.body, maxLines = 1)
    }
}

internal fun amountOf(a: ScannedAccount): String {
    val eth = a.balances[AssetId.ETH] ?: java.math.BigInteger.ZERO
    if (eth.signum() > 0) return Money.amountWithUnit(eth, AssetId.ETH)
    val other = a.balances.entries.firstOrNull { it.key != AssetId.ETH && it.value.signum() > 0 }
    return if (other != null) Money.amountWithUnit(other.value, other.key) else Money.amountWithUnit(java.math.BigInteger.ZERO, AssetId.ETH)
}
