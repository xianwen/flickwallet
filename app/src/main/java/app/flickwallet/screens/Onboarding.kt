package app.flickwallet.screens

import android.app.Activity
import android.content.ClipboardManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.relocation.bringIntoViewRequester
import app.flickwallet.ui.FlickTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import app.flickwallet.core.FlickCore
import app.flickwallet.data.eth.ScannedAccount
import app.flickwallet.data.format.Money
import app.flickwallet.model.AppModel
import app.flickwallet.model.PhraseCheck
import app.flickwallet.model.PhraseMask
import app.flickwallet.nav.Nav
import app.flickwallet.nav.Route
import app.flickwallet.ui.Gap
import app.flickwallet.ui.Heading
import app.flickwallet.ui.Icon
import app.flickwallet.ui.Icons
import app.flickwallet.ui.Note
import app.flickwallet.ui.PrimaryButton
import app.flickwallet.ui.RadioDot
import app.flickwallet.ui.Screen
import app.flickwallet.ui.SecondaryButton
import app.flickwallet.ui.Section
import app.flickwallet.ui.Shapes
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.colors
import app.flickwallet.ui.fieldBox
import app.flickwallet.ui.shortAddress

import app.flickwallet.data.format.AccountPick
import app.flickwallet.data.price.UsdPrices
import app.flickwallet.data.store.WalletEntry
import app.flickwallet.model.DebugEndpoints
import app.flickwallet.model.SendReasons
import app.flickwallet.ui.Divider
import app.flickwallet.ui.LinkButton
import app.flickwallet.ui.StepRow
import app.flickwallet.ui.StepState
import app.flickwallet.ui.spokenAmount
const val WELCOME_LINE = "Bitcoin, Ethereum, Tron and Solana."

@Composable
fun WelcomeScreen(nav: Nav, model: AppModel) {
    LaunchedEffect(Unit) { model.dropPendingPin() }
    fun skipPin() = DebugEndpoints.noAuthVault
    Screen(
        pane = "Welcome",
        gradient = true,
        bottom = {
            PrimaryButton("Create wallet", { nav.push(if (skipPin()) Route.Backup else Route.SetPin(Route.SetPinPurpose.CREATE)) }, Modifier.fillMaxWidth())
            Gap(12.dp)
            SecondaryButton("Import wallet", { nav.push(if (skipPin()) Route.Import() else Route.SetPin(Route.SetPinPurpose.IMPORT)) }, Modifier.fillMaxWidth())
        },
    ) {
        Section {
            Gap(120.dp)
            Heading("Flick Wallet")
            Gap(12.dp)
            Txt(WELCOME_LINE, T.body, colors.ink2)
        }
    }
}

@Composable
fun WordGrid(words: List<String>) {
    val shown = PhraseMask.words(words)
    val oneColumn = LocalConfiguration.current.fontScale >= 1.5f
    val perRow = if (oneColumn) 1 else 2
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        words.indices.chunked(perRow).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { i ->
                    Row(
                        Modifier.weight(1f).heightIn(min = 56.dp).clip(RoundedCornerShape(Shapes.input)).background(colors.sunk).padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Txt("${i + 1}", T.uiRegular, colors.ink2, Modifier.widthIn(min = 32.dp))
                        Txt(shown[i], T.titleRegular, modifier = Modifier.testTag(PhraseTags.word(i)))
                    }
                }
                if (row.size < perRow) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
fun BackupScreen(nav: Nav, model: AppModel) {
    var words by remember { mutableStateOf(model.pendingWords) }
    LaunchedEffect(Unit) { if (words.isEmpty()) words = model.createWallet() }
    Screen(
        pane = "Your recovery phrase",
        onBack = {
            model.discardPending()
            nav.back()
        },
        bottom = { PrimaryButton("I wrote it down", { nav.push(Route.CheckPhrase) }, Modifier.fillMaxWidth(), enabled = words.isNotEmpty()) },
    ) {
        Section {
            Heading("Your recovery phrase")
            Gap(12.dp)
            val lead = if (model.adding && words.isNotEmpty()) "Write these 12 words for ${model.pendingName} on paper, in order." else "Write these 12 words on paper, in order."
            Txt("$lead Anyone who has them can take your funds.", T.body, colors.ink2)
            Gap(20.dp)
            WordGrid(words)
        }
    }
}

object PhraseTags {
    const val PREFIX = "phrase:"

    fun chip(i: Int) = "chip:$i"

    fun word(i: Int) = "${PREFIX}word:$i"
    fun chipWord(i: Int) = "${PREFIX}chip:$i"
    fun slot(i: Int) = "${PREFIX}slot:$i"
    fun suggestion(i: Int) = "${PREFIX}sugg:$i"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CheckPhraseScreen(nav: Nav, model: AppModel, activity: Activity) {
    val positions = model.checkPositions
    val words = model.pendingWords
    val shown = PhraseMask.words(words)
    val chips = remember { PhraseCheck.chips(words, positions) }
    val filled = remember { mutableStateListOf<Int?>(null, null, null) }
    var active by remember { mutableIntStateOf(0) }
    var wrong by remember { mutableStateOf<Pair<Int, String>?>(null) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun save() {
        saving = true
        scope.launch {
            when (val r = model.savePending(activity)) {
                AppModel.SaveResult.Ok -> {
                    model.finishCreate()
                    nav.reset(Route.Home)
                }
                AppModel.SaveResult.Cancelled -> error = "Not saved. Tap a word again to retry."
                is AppModel.SaveResult.Failed -> error = "Couldn't save the wallet: ${r.message}"
            }
            saving = false
        }
    }

    Screen(pane = "Check your phrase", onBack = { nav.back() }) {
        Section {
            Heading("Check your phrase")
            Gap(12.dp)
            Txt("Tap words ${positions[0] + 1}, ${positions[1] + 1} and ${positions[2] + 1}.", T.body, colors.ink2)
            Gap(20.dp)
            positions.forEachIndexed { slot, pos ->
                val value = filled[slot]
                val isActive = slot == active && value == null
                val isWrong = wrong?.first == slot
                val slotMod = when {
                    value != null -> Modifier.clip(RoundedCornerShape(Shapes.input)).background(colors.accentSoft)
                    isWrong -> Modifier.fieldBox(false, true, colors).background(colors.dangerSoft, RoundedCornerShape(Shapes.input))
                    else -> Modifier.fieldBox(isActive, false, colors)
                }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp).then(slotMod).padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Txt("Word ${pos + 1}", T.uiRegular, colors.ink2, Modifier.widthIn(min = 80.dp))
                    Txt(
                        value?.let { shown[it] } ?: (if (isWrong) wrong!!.second else ""),
                        T.titleRegular,
                        if (isWrong) colors.danger else colors.ink,
                        Modifier.weight(1f).testTag(PhraseTags.slot(slot)),
                    )
                    if (value != null) Icon(Icons.Check, colors.accentText)
                }
                Gap(12.dp)
            }
            wrong?.let { (slot, word) ->
                Row(
                    Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Alert, colors.danger, 20.dp)
                    Spacer(Modifier.width(8.dp))
                    Txt("Word ${positions[slot] + 1} is not $word. Check your paper.", T.uiRegular, colors.danger)
                }
                Gap(12.dp)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                chips.forEach { idx ->
                    val used = idx in filled
                    Box(
                        Modifier.testTag(PhraseTags.chip(idx)).heightIn(min = 52.dp).widthIn(min = 96.dp).clip(RoundedCornerShape(Shapes.input))
                            .then(if (used) Modifier.background(colors.mutedBg) else Modifier.border(1.dp, colors.lineStrong, RoundedCornerShape(Shapes.input)))
                            .clickable(enabled = !used && !saving, role = Role.Button) {
                                val slot = filled.indexOfFirst { it == null }
                                if (slot < 0) return@clickable
                                if (PhraseCheck.accepts(words, positions, slot, idx)) {
                                    filled[slot] = idx
                                    wrong = null
                                    active = slot + 1
                                    if (filled.all { it != null }) save()
                                } else {
                                    wrong = slot to shown[idx]
                                }
                            }
                            .padding(horizontal = 16.dp),
                        contentAlignment = Alignment.Center,
                    ) { Txt(shown[idx], T.body, if (used) colors.ink3 else colors.ink, Modifier.testTag(PhraseTags.chipWord(idx))) }
                }
            }
            error?.let {
                Gap(16.dp)
                Txt(it, T.uiRegular, colors.danger)
                Gap(8.dp)
                SecondaryButton("Try again", { save() }, Modifier.fillMaxWidth(), enabled = !saving)
            }
        }
    }
}

@Composable
fun ImportScreen(nav: Nav, model: AppModel, activity: Activity, rekey: Boolean = false) {
    var field by remember { mutableStateOf(TextFieldValue("")) }
    var focused by remember { mutableStateOf(false) }
    var submitted by remember { mutableStateOf<AppModel.ImportResult?>(null) }
    var busy by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<String?>(null) }
    var pasted by remember { mutableStateOf<String?>(null) }
    var refused by remember { mutableStateOf<String?>(null) }
    var duplicate by remember { mutableStateOf<Pair<String, WalletEntry>?>(null) }
    val scope = rememberCoroutineScope()
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    fun clearPastedClip() {
        val p = pasted ?: return
        val cm = activity.getSystemService(ClipboardManager::class.java)
        val now = runCatching { cm.primaryClip?.getItemAt(0)?.coerceToText(activity)?.toString() }.getOrNull()
        if (now == p) cm.clearPrimaryClip()
        pasted = null
    }
    val wordlist = remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(Unit) { wordlist.value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { FlickCore.wordlist } }
    val wordSet = remember(wordlist.value) { wordlist.value.toHashSet() }

    val words = field.text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    val n = words.size
    val complete = if (field.text.endsWith(" ") || field.text.endsWith("\n")) words else words.dropLast(1)
    val unknown = if (wordSet.isEmpty()) -1 else complete.indexOfFirst { it.lowercase() !in wordSet }
    val countError = (submitted as? AppModel.ImportResult.WrongCount)?.takeIf { n != 12 && n != 24 }
    val counter = when {
        countError != null || n > 24 -> "$n words"
        n <= 12 -> "$n of 12 words"
        else -> "$n of 24 words"
    }
    val current = if (field.text.isNotEmpty() && !field.text.last().isWhitespace()) words.lastOrNull()?.lowercase() else null
    val suggestions = if (current == null || current in wordSet) emptyList() else wordlist.value.filter { it.startsWith(current) }.take(4)

    fun doImport() {
        busy = true
        saveError = null
        if (rekey) {
            scope.launch {
                val text = field.text
                saveError = model.rekey(activity, text)
                busy = false
                if (saveError == null) {
                    clearPastedClip()
                    nav.back()
                } else if (saveError!!.startsWith("This phrase is for a different wallet")) {
                    refused = text
                }
            }
            return
        }
        scope.launch {
            val r = model.importPhrase(field.text)
            submitted = r
            val dup = if (r == AppModel.ImportResult.Ok) model.duplicateOfPending() else null
            if (dup != null) {
                model.discardPending()
                duplicate = field.text to dup
                keyboard?.hide()
            } else if (r == AppModel.ImportResult.Ok) {
                when (val s = model.savePending(activity)) {
                    AppModel.SaveResult.Ok -> {
                        clearPastedClip()
                        nav.push(Route.ImportScan)
                    }
                    AppModel.SaveResult.Cancelled -> saveError = "Not saved. Tap Import to try again."
                    is AppModel.SaveResult.Failed -> saveError = "Couldn't save the wallet: ${s.message}"
                }
            }
            busy = false
        }
    }

    val heldBy = remember { model.importDuplicate.also { model.importDuplicate = null } }
    val dupHere = duplicate?.takeIf { it.first == field.text }?.second
    val dupView = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
    LaunchedEffect(dupHere) { if (dupHere != null) { kotlinx.coroutines.delay(150); dupView.bringIntoView() } }
    val errorText = when {
        dupHere != null -> "This phrase is already on this phone as ${dupHere.name}."
        heldBy != null && field.text.isEmpty() -> "This account is already on this phone as $heldBy."
        unknown >= 0 -> "Word ${unknown + 1} is not a recovery word."
        countError != null -> "Flick Wallet takes 12 or 24 words. You entered $n."
        submitted == AppModel.ImportResult.BadChecksum -> "These $n words don't form a valid phrase. Check the order and spelling."
        else -> saveError
    }

    val title = if (rekey) "Enter your phrase" else "Import wallet"
    Screen(
        pane = title,
        onBack = { nav.back() },
        bottom = { PrimaryButton(if (rekey) "Turn on Send" else "Import", { doImport() }, Modifier.fillMaxWidth(), enabled = n >= 1 && unknown < 0 && !busy && field.text != refused && dupHere == null) },
    ) {
        Section {
            Heading(title)
            Gap(12.dp)
            val rekeyLead = if (model.walletList.value.size >= 2) {
                "Enter ${model.wallet.value?.name}'s recovery phrase to turn Send back on. Wallets with the same phrase turn on too."
            } else {
                "Enter the recovery phrase of this wallet to turn Send back on."
            }
            val keyLine = SendReasons.helper(SendReasons.KEY_CHANGED)
            Txt(if (rekey) "$keyLine $rekeyLead" else "Enter your recovery phrase.", T.body, colors.ink2)
            Gap(20.dp)
            Txt("Recovery phrase", T.uiRegular, colors.ink2)
            Gap(8.dp)
            Box(Modifier.fillMaxWidth().heightIn(min = 140.dp).fieldBox(focused, errorText != null && saveError == null, colors).padding(16.dp)) {
                FlickTextField(
                    field,
                    {
                        field = it
                        if (submitted != AppModel.ImportResult.Ok) submitted = null
                    },
                    Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }.semantics {
                        contentDescription = "Recovery phrase"
                        if (errorText != null) error(errorText)
                    },
                    textStyle = T.body.copy(color = colors.ink),
                    visualTransformation = UnderlineWord(unknown, colors.danger, PhraseMask.active),
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false,
                        keyboardType = KeyboardType.Password, imeAction = ImeAction.Done,
                    ),
                )
            }
            Gap(12.dp)
            val stackCounter = dupHere != null && LocalConfiguration.current.fontScale >= 1.3f
            if (stackCounter) Txt(counter, T.uiRegular, colors.ink2)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (stackCounter) Spacer(Modifier.weight(1f)) else Txt(counter, T.uiRegular, colors.ink2, Modifier.weight(1f))
                if (dupHere != null) {
                    LinkButton("Add account", {
                        dupHere.groupId?.let { g ->
                            scope.launch {
                                var r = model.addAccount(g)
                                if (r == AppModel.AccountAdd.NeedsAuth) r = model.addAccountWithAuth(activity, g)
                                if (r is AppModel.AccountAdd.Added) {
                                    clearPastedClip()
                                    model.discardPending()
                                    nav.reset(Route.Home)
                                }
                            }
                        }
                    })
                    Spacer(Modifier.width(8.dp))
                }
                SecondaryButton("Paste", {
                    val cm = activity.getSystemService(ClipboardManager::class.java)
                    val text = cm.primaryClip?.getItemAt(0)?.coerceToText(activity)?.toString() ?: ""
                    field = TextFieldValue(text, TextRange(text.length))
                    pasted = text
                }, icon = Icons.Paste)
            }
            if (suggestions.isNotEmpty()) {
                Gap(12.dp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    suggestions.forEachIndexed { i, s ->
                        Box(
                            Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(Shapes.input)).border(1.dp, colors.lineStrong, RoundedCornerShape(Shapes.input))
                                .clickable(role = Role.Button) {
                                    val t = field.text.dropLast(current!!.length) + s + " "
                                    field = TextFieldValue(t, TextRange(t.length))
                                }.padding(horizontal = 14.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Txt(
                                if (PhraseMask.active) PhraseMask.bullets(s) else s,
                                T.body,
                                modifier = Modifier.testTag(PhraseTags.suggestion(i)),
                            )
                        }
                    }
                }
            }
            errorText?.let {
                Gap(12.dp)
                Row(Modifier.bringIntoViewRequester(dupView).semantics { liveRegion = LiveRegionMode.Assertive }, verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Alert, colors.danger, 20.dp)
                    Spacer(Modifier.width(8.dp))
                    Txt(it, if (dupHere != null) T.body else T.uiRegular, colors.danger)
                }
            }
        }
    }
}

@Composable
fun ImportScanScreen(nav: Nav, model: AppModel) {
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(attempt) {
        failed = false
        val accounts = runCatching { model.scanAccounts() }.getOrNull()
        if (accounts == null) {
            failed = true
            return@LaunchedEffect
        }
        val used = accounts.filter { it.used }
        if (used.size > 1) {
            nav.replaceTop(Route.PickAccount)
        } else if (model.chooseAccount(used.firstOrNull()?.index ?: 0)) {
            nav.reset(Route.Home)
        } else {
            nav.back()
        }
    }
    val cancel: () -> Unit = {
        scope.launch {
            model.cancelImport()
            nav.back()
        }
    }
    if (failed) {
        Screen(
            pane = "Offline",
            onSystemBack = cancel,
            bottom = {
                PrimaryButton("Try again", { attempt++ }, Modifier.fillMaxWidth())
                Gap(12.dp)
                SecondaryButton("Use account 1", {
                    scope.launch {
                        if (model.chooseAccount(0)) nav.reset(Route.Home) else nav.back()
                    }
                }, Modifier.fillMaxWidth())
            },
        ) {
            Section {
                Gap(24.dp)
                Heading("Offline")
                Gap(12.dp)
                Txt("Offline. Phrase saved. Try again.", T.body, colors.ink2)
            }
        }
    } else {
        Screen(
            pane = "Finding your accounts",
            onSystemBack = cancel,
            bottom = { SecondaryButton("Cancel", cancel, Modifier.fillMaxWidth()) },
        ) {
            Section {
                Gap(24.dp)
                Heading("Finding your accounts")
                Gap(20.dp)
                StepRow("Checking accounts 1 to 5", StepState.ACTIVE)
            }
        }
    }
}

@Composable
fun PickAccountScreen(nav: Nav, model: AppModel) {
    val used = model.scanned.filter { it.used }
    var selected by remember { mutableIntStateOf(used.minOf { it.index }) }
    val scope = rememberCoroutineScope()
    val stack = LocalConfiguration.current.fontScale >= 1.5f
    Screen(
        pane = "Pick an account",
        onSystemBack = {
            scope.launch {
                model.cancelImport()
                nav.back()
            }
        },
        bottom = {
            PrimaryButton("Continue", {
                scope.launch {
                    if (model.chooseAccount(selected)) nav.reset(Route.Home) else nav.back()
                }
            }, Modifier.fillMaxWidth())
        },
    ) {
        Section {
            Heading("Pick an account")
            Gap(12.dp)
            Txt("This phrase has ${used.size} accounts with funds.", T.body, colors.ink2)
            Gap(16.dp)
        }
        Column(Modifier.fillMaxWidth().semantics { contentDescription = "Accounts" }.selectableGroup()) {
            val prices = model.home.value?.prices ?: UsdPrices.NONE
            used.forEach { a -> AccountRow(a, a.index == selected, stack, prices) { selected = a.index } }
        }
        Section {
            Gap(16.dp)
            Txt("You can add more accounts from this phrase later.", T.uiRegular, colors.ink2)
        }
    }
}

@Composable
private fun AccountRow(a: ScannedAccount, on: Boolean, stack: Boolean, prices: UsdPrices, onClick: () -> Unit) {
    val amount = AccountPick.amount(a.balances, prices) ?: "${a.nonce} transactions"
    Row(
        Modifier.fillMaxWidth().heightIn(min = 72.dp)
            .selectable(selected = on, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = "Account ${a.index + 1}, ${shortAddress(a.address)}, ${spokenAmount(amount)}" }
            .padding(horizontal = Shapes.gutter, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioDot(on)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Txt("Account ${a.index + 1}", T.body)
            Txt(shortAddress(a.address), T.uiRegular, colors.ink2)
            if (stack) Txt(amount, T.uiRegular, colors.ink2)
        }
        if (!stack) Txt(amount, T.body)
    }
    Divider()
}

private class UnderlineWord(
    private val index: Int,
    private val color: androidx.compose.ui.graphics.Color,
    private val mask: Boolean = false,
) : androidx.compose.ui.text.input.VisualTransformation {
    override fun filter(raw: androidx.compose.ui.text.AnnotatedString): androidx.compose.ui.text.input.TransformedText {
        val text = if (mask) androidx.compose.ui.text.AnnotatedString(PhraseMask.bullets(raw.text)) else raw
        if (index < 0) return androidx.compose.ui.text.input.TransformedText(text, androidx.compose.ui.text.input.OffsetMapping.Identity)
        val m = Regex("\\S+").findAll(text.text).elementAtOrNull(index)
            ?: return androidx.compose.ui.text.input.TransformedText(text, androidx.compose.ui.text.input.OffsetMapping.Identity)
        val styled = androidx.compose.ui.text.buildAnnotatedString {
            append(text)
            addStyle(
                androidx.compose.ui.text.SpanStyle(color = color, textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline),
                m.range.first, m.range.last + 1,
            )
        }
        return androidx.compose.ui.text.input.TransformedText(styled, androidx.compose.ui.text.input.OffsetMapping.Identity)
    }
}

@Composable
internal fun phraseMaskTransformation(): androidx.compose.ui.text.input.VisualTransformation = UnderlineWord(-1, colors.danger, PhraseMask.active)
