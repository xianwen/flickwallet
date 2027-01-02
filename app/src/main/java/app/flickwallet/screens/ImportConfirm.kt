package app.flickwallet.screens

import app.flickwallet.nav.openImport
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import app.flickwallet.ui.CoinIcon
import app.flickwallet.ui.OptionSheet
import app.flickwallet.ui.SheetOption
import app.flickwallet.ui.shortAddress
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
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.flickwallet.ui.LocalLeaving
import app.flickwallet.R
import app.flickwallet.data.eth.ScannedAccount
import app.flickwallet.data.store.WalletRules
import app.flickwallet.model.AppModel
import app.flickwallet.model.WalletOnboarding
import app.flickwallet.nav.Nav
import app.flickwallet.nav.Route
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
    const val CHOOSER = "import-confirm-chooser"
    fun option(i: Int) = "import-confirm-option-$i"
    fun full(index: Int, chain: app.flickwallet.core.ChainKind) = "import-confirm-full-$index-${chain.name.lowercase()}"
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
        Spacer(Modifier.height(if (single) 16.dp else 8.dp))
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
            val first = accounts.first().index
            var shown by rememberSaveable(plan?.gen) { mutableIntStateOf(first) }
            if (accounts.none { it.index == shown }) shown = first
            var choosing by rememberSaveable { mutableStateOf(false) }
            val names = accounts.associate { it.index to planName(it, plan?.names?.get(it.index), title, accounts.size) }
            val count = stringResource(R.string.import_confirm_title, accounts.size)
            AccountChooser(names.getValue(shown), count) { choosing = true }
            NetworkList(shown, plan?.chains?.get(shown).orEmpty(), Modifier.testTag(ImportConfirmTags.LIST))
            if (choosing) {
                OptionSheet(count, onClose = { choosing = false }) { close ->
                    accounts.forEach { a ->
                        val name = names.getValue(a.index)
                        Box(Modifier.testTag(ImportConfirmTags.option(a.index))) {
                            SheetOption(a.index == shown, { shown = a.index; close() }, said = name) {
                                Txt(name, T.body, maxLines = 2)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun planName(a: ScannedAccount, stored: WalletRules.StoredName?, wallet: String, count: Int): String {
    val n = if (stored == null) WalletRules.poolAccountN(a.index, emptyList()) else stored.n
    val own = if (n != null) stringResource(R.string.name_generated_account, n) else stored!!.text
    val custom = stored != null && stored.n == null && !stored.auto
    return app.flickwallet.model.AccountNames.pick(own, custom, wallet, count)
}

@Composable
private fun AccountChooser(name: String, count: String, onOpen: () -> Unit) {
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)
    if (androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.3f) {
        Row(
            Modifier.padding(horizontal = Shapes.gutter, vertical = 8.dp).fillMaxWidth().heightIn(min = 56.dp)
                .clip(shape).background(colors.raised)
                .clickable(role = Role.Button, onClick = onOpen)
                .semantics(mergeDescendants = true) { }
                .testTag(ImportConfirmTags.CHOOSER)
                .padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Txt(name, T.bodyMedium)
                Txt(count, T.uiRegular, colors.ink2, Modifier.testTag(ImportConfirmTags.COUNT))
            }
            Spacer(Modifier.width(4.dp))
            Icon(Icons.ChevronDown, colors.ink2, 20.dp)
        }
        return
    }
    Row(
        Modifier.padding(horizontal = Shapes.gutter, vertical = 8.dp).fillMaxWidth().heightIn(min = 56.dp)
            .clip(shape).background(colors.raised)
            .clickable(role = Role.Button, onClick = onOpen)
            .semantics(mergeDescendants = true) { }
            .testTag(ImportConfirmTags.CHOOSER)
            .padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Txt(name, T.bodyMedium, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        Txt(count, T.uiRegular, colors.ink2, Modifier.testTag(ImportConfirmTags.COUNT))
        Spacer(Modifier.width(4.dp))
        Icon(Icons.ChevronDown, colors.ink2, 20.dp)
    }
}

@Composable
private fun WalletReview(index: Int, chains: List<app.flickwallet.core.ChainKey>) {
    NetworkList(index, chains, Modifier.testTag(ImportConfirmTags.WALLET))
}

private fun networkName(chain: app.flickwallet.core.ChainKind): Pair<String, String> = when (chain) {
    app.flickwallet.core.ChainKind.BTC -> "Bitcoin" to "BTC"
    app.flickwallet.core.ChainKind.BNB -> app.flickwallet.core.ChainKind.BNB_NAME to "BNB"
    app.flickwallet.core.ChainKind.ETH -> "Ethereum" to "ETH"
    app.flickwallet.core.ChainKind.TRON -> "Tron" to "TRX"
    app.flickwallet.core.ChainKind.SOLANA -> "Solana" to "SOL"
}

@Composable
private fun NetworkList(index: Int, chains: List<app.flickwallet.core.ChainKey>, modifier: Modifier = Modifier) {
    val byChain = chains.associateBy { it.chain }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    Column(modifier.fillMaxWidth().padding(top = 4.dp)) {
        app.flickwallet.core.NetworkOrder.DISPLAY.filter { it != app.flickwallet.core.ChainKind.BNB || it in byChain }.forEachIndexed { i, chain ->
            if (i > 0) Box(Modifier.fillMaxWidth().padding(start = Shapes.gutter + 52.dp, end = Shapes.gutter).height(1.dp).background(colors.line))
            NetworkRow(index, chain, byChain[chain]?.address, open == chain.name) { open = if (open == chain.name) null else chain.name }
        }
    }
}

@Composable
private fun NetworkRow(index: Int, chain: app.flickwallet.core.ChainKind, address: String?, expanded: Boolean, onToggle: () -> Unit) {
    val (name, symbol) = networkName(chain)
    val action = stringResource(if (expanded) R.string.import_review_hide_address else R.string.import_review_show_address)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 72.dp)
            .background(if (expanded) colors.sunk else androidx.compose.ui.graphics.Color.Transparent)
            .then(if (address != null) Modifier.clickable(onClickLabel = action, role = Role.Button, onClick = onToggle) else Modifier)
            .semantics(mergeDescendants = true) { }
            .testTag(ImportConfirmTags.address(index, chain))
            .padding(start = Shapes.gutter, end = Shapes.gutter, top = 12.dp, bottom = if (expanded) 20.dp else 12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(Modifier.padding(top = 2.dp)) { CoinIcon(symbol, size = 36.dp) }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Txt(name, T.bodyMedium)
            Spacer(Modifier.height(if (expanded) 8.dp else 2.dp))
            when {
                address == null -> Txt(stringResource(R.string.import_review_no_address), T.uiRegular, colors.ink2)
                expanded -> EvenAddress(address, Modifier.testTag(ImportConfirmTags.full(index, chain)))
                else -> Box(Modifier.clearAndSetSemantics { contentDescription = address }) {
                    Txt(shortAddress(address), T.uiRegular.copy(fontFamily = app.flickwallet.ui.AddressFace.family), colors.ink2)
                }
            }
        }
        if (address != null) {
            Spacer(Modifier.width(8.dp))
            Box(Modifier.padding(top = 8.dp)) { Icon(if (expanded) Icons.ChevronUp else Icons.ChevronDown, colors.ink2, 20.dp) }
        }
    }
}

@Composable
private fun EvenAddress(address: String, modifier: Modifier = Modifier) {
    val style = T.uiRegular.copy(fontFamily = app.flickwallet.ui.AddressFace.family, lineHeight = 23.sp)
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr) {
        androidx.compose.foundation.layout.BoxWithConstraints(modifier.fillMaxWidth()) {
            val whole = remember(address, style) { measurer.measure(address, style, softWrap = false, maxLines = 1).size.width.coerceAtLeast(1) }
            val lines = ((whole + constraints.maxWidth - 1) / constraints.maxWidth).coerceAtLeast(1)
            val each = (address.length + lines - 1) / lines
            Box(Modifier.clearAndSetSemantics { contentDescription = address }) {
                Txt(address.chunked(each).joinToString("\n"), style)
            }
        }
    }
}
