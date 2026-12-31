package app.flickwallet.screens

import app.flickwallet.nav.openImport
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.flickwallet.ui.LocalLeaving
import app.flickwallet.R
import app.flickwallet.data.eth.ScannedAccount
import app.flickwallet.data.store.WalletRules
import app.flickwallet.model.AppModel
import app.flickwallet.model.WalletOnboarding
import app.flickwallet.nav.Nav
import app.flickwallet.nav.Route
import app.flickwallet.ui.Divider
import app.flickwallet.ui.Heading
import app.flickwallet.ui.Icon
import app.flickwallet.ui.Icons
import app.flickwallet.ui.PrimaryButton
import app.flickwallet.ui.Screen
import app.flickwallet.ui.Section
import app.flickwallet.ui.Shapes
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.colors

object ImportConfirmTags {
    const val LIST = "import-confirm-list"
    const val DONE = "import-confirm-done"
    const val MESSAGE = "import-confirm-message"
    const val COUNT = "import-confirm-count"
    const val WALLET = "import-confirm-wallet"
    fun address(index: Int, chain: app.flickwallet.core.ChainKind) = "import-confirm-address-$index-${chain.name.lowercase()}"
    const val UNCHECKED = "import-confirm-unchecked"

    fun row(i: Int) = "import-confirm-row-$i"
}

@Composable
fun ImportConfirmScreen(nav: Nav, model: AppModel) {
    val plan by model.importPlan.collectAsStateWithLifecycle()
    val step by model.importStep.collectAsStateWithLifecycle()
    val committing = step == WalletOnboarding.ImportStep.Committing
    var leaving by remember { mutableStateOf(false) }

    var failure by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(step) {
        when (val st = step) {
            WalletOnboarding.ImportStep.Refused -> {
                model.consumeImportStep(st)
                nav.openImport(replace = true)
            }
            is WalletOnboarding.ImportStep.Failed -> {
                if (plan?.accounts?.size?.let { it > 1 } == true) {
                    failure = st.message
                    model.consumeImportStep(st)
                } else {
                    model.consumeImportStep(st)
                    model.noteImportNotice(st.message)
                    nav.openImport(replace = true)
                }
            }
            WalletOnboarding.ImportStep.Committing -> failure = null
            else -> Unit
        }
    }

    fun leave() {
        if (committing || leaving) return
        leaving = true
        model.startLeave { l ->
            when (l) {
                is WalletOnboarding.Leave.Opened -> Unit
                is WalletOnboarding.Leave.Abandoned ->
                    if (l.first) nav.popTo { it == Route.Welcome } else if (nav.top == Route.ImportConfirm) nav.openImport(replace = true)
            }
        }.invokeOnCompletion { if (it != null) leaving = false }
    }

    val accounts = plan?.accounts
    if (accounts == null) {
        val exiting = leaving || LocalLeaving.current
        if (!exiting && step == null) {
            LaunchedEffect(Unit) { if (nav.top == Route.ImportConfirm) nav.openImport(replace = true) }
        }
        return
    }

    val title = model.pendingName
    val single = plan?.single == true
    Screen(
        pane = title,
        title = stringResource(R.string.import_review_title),
        onBack = { leave() },
        bottom = {
            Column(Modifier.fillMaxWidth().padding(horizontal = Shapes.gutter, vertical = 16.dp)) {
                failure?.let { Txt(it, T.uiRegular, colors.danger, Modifier.padding(bottom = 12.dp).testTag(ImportConfirmTags.MESSAGE)) }
                PrimaryButton(
                    stringResource(R.string.welcome_import), { if (!committing && !leaving) model.startCommit() },
                    Modifier.fillMaxWidth().testTag(ImportConfirmTags.DONE), enabled = !committing && !leaving,
                )
            }
        },
    ) {
        Section {
            Heading(title)
        }
        if (single && plan?.unavailable == true) {
            Row(
                Modifier.padding(horizontal = Shapes.gutter, vertical = 8.dp).testTag(ImportConfirmTags.UNCHECKED)
                    .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.Top,
            ) {
                Icon(Icons.Alert, colors.danger, 20.dp)
                Spacer(Modifier.width(8.dp))
                Txt(stringResource(R.string.import_review_unchecked), T.uiRegular, colors.danger)
            }
        }
        if (single) {
            WalletReview(0, plan?.chains?.get(0).orEmpty())
        } else {
            Txt(
                stringResource(R.string.import_confirm_title, accounts.size), T.uiRegular, colors.ink2,
                Modifier.padding(horizontal = Shapes.gutter, vertical = 8.dp).testTag(ImportConfirmTags.COUNT),
            )
            Column(Modifier.fillMaxWidth().padding(top = 4.dp).testTag(ImportConfirmTags.LIST)) {
                accounts.forEachIndexed { i, a ->
                    if (i > 0) Divider()
                    ConfirmRow(a, plan?.names?.get(a.index), plan?.chains?.get(a.index).orEmpty())
                }
            }
        }
    }
}

@Composable
private fun WalletReview(index: Int, chains: List<app.flickwallet.core.ChainKey>) {
    Column(Modifier.fillMaxWidth().padding(horizontal = Shapes.gutter, vertical = 12.dp).testTag(ImportConfirmTags.WALLET)) {
        AddressLines(index, chains)
    }
}

@Composable
private fun AddressLines(index: Int, chains: List<app.flickwallet.core.ChainKey>) {
    val byChain = chains.associateBy { it.chain }
    app.flickwallet.core.NetworkOrder.DISPLAY.forEachIndexed { i, chain ->
        val key = byChain[chain]
        Column(
            Modifier.fillMaxWidth().padding(top = if (i == 0) 0.dp else 12.dp).testTag(ImportConfirmTags.address(index, chain))
                .semantics(mergeDescendants = true) { },
        ) {
            Txt(stringResource(networkLabel(chain)), T.uiRegular, colors.ink2)
            if (key != null) EvenAddress(key.address) else Txt(stringResource(R.string.import_review_no_address), T.body)
        }
    }
}

private fun networkLabel(chain: app.flickwallet.core.ChainKind): Int = when (chain) {
    app.flickwallet.core.ChainKind.BTC -> R.string.send_address_btc
    app.flickwallet.core.ChainKind.ETH -> R.string.send_address_eth
    app.flickwallet.core.ChainKind.TRON -> R.string.send_address_tron
    app.flickwallet.core.ChainKind.SOLANA -> R.string.send_address_sol
}

@Composable
private fun ConfirmRow(a: ScannedAccount, name: WalletRules.StoredName?, chains: List<app.flickwallet.core.ChainKey>) {
    Column(
        Modifier.fillMaxWidth().heightIn(min = 73.dp).testTag(ImportConfirmTags.row(a.index))
            .semantics(mergeDescendants = true) { }
            .padding(horizontal = Shapes.gutter, vertical = 12.dp),
    ) {
        val n = if (name == null) WalletRules.poolAccountN(a.index, emptyList()) else name.n
        Txt(
            if (n != null) stringResource(R.string.name_generated_account, n) else name!!.text,
            T.body.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), maxLines = 2,
        )
        Spacer(Modifier.padding(top = 8.dp))
        AddressLines(a.index, chains)
    }
}

@Composable
private fun EvenAddress(address: String) {
    val style = T.body.copy(fontFamily = app.flickwallet.ui.AddressFace.family)
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr) {
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
            val whole = remember(address, style) { measurer.measure(address, style, softWrap = false, maxLines = 1).size.width.coerceAtLeast(1) }
            val lines = ((whole + constraints.maxWidth - 1) / constraints.maxWidth).coerceAtLeast(1)
            val each = (address.length + lines - 1) / lines
            Column(Modifier.clearAndSetSemantics { contentDescription = address }) {
                address.chunked(each).forEach { Txt(it, style) }
            }
        }
    }
}
