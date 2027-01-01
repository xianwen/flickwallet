package app.flickwallet.screens

import android.content.ClipboardManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import app.flickwallet.R
import app.flickwallet.core.AddressBookCore
import app.flickwallet.core.ChainKind
import app.flickwallet.core.Network
import app.flickwallet.data.store.AddressBook
import app.flickwallet.data.store.BookEntry
import app.flickwallet.data.store.Direction
import app.flickwallet.data.store.TxRow
import app.flickwallet.model.AddressBookModel
import app.flickwallet.model.AppModel
import app.flickwallet.model.DetailRows
import app.flickwallet.ui.CoinIcon
import app.flickwallet.ui.FlickTextField
import app.flickwallet.ui.Gap
import app.flickwallet.ui.Icon
import app.flickwallet.ui.IconButton
import app.flickwallet.ui.Icons
import app.flickwallet.ui.ModalWindow
import app.flickwallet.ui.PrimaryButton
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.address
import app.flickwallet.ui.colors
import kotlinx.coroutines.launch

object BookTags {
    const val OPEN = "book-open"
    const val WINDOW = "book-window"
    const val SEARCH = "book-search"
    const val ADD = "book-add"
    const val ADDRESS = "book-editor-address"
    const val NAME = "book-editor-name"
    const val SAVE = "book-editor-save"
    const val SAVE_DIFFERENT = "book-editor-save-different"
    const val SAVE_FROM_SENT = "book-save-from-sent"
    const val PICKED = "book-picked"
    const val PICKED_CHANGE = "book-picked-change"
    const val PASTE = "book-editor-paste"
    const val CLEAR = "book-editor-clear"
    const val LOOKALIKE = "book-lookalike"
    const val EMPTY = "book-empty"
    fun row(id: Long) = "book-row-$id"
}

internal fun chainSymbol(chain: ChainKind): String = when (chain) {
    ChainKind.BNB -> "BNB"
    ChainKind.ETH -> "ETH"
    ChainKind.BTC -> "BTC"
    ChainKind.TRON -> "TRX"
    ChainKind.SOLANA -> "SOL"
}

@Composable
internal fun BookNetworkLine(chain: ChainKind, network: Network, modifier: Modifier = Modifier) {
    val mark = 16.dp * LocalDensity.current.fontScale
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        CoinIcon(chainSymbol(chain), size = mark)
        Spacer(Modifier.width(8.dp))
        Txt(DetailRows.network(chain, network), T.meta, colors.ink2)
    }
}

@Composable
internal fun BookEntryRow(onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.Button, onClick = onClick)
            .testTag(BookTags.OPEN).padding(start = 16.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Book, colors.accentText, 22.dp)
        Spacer(Modifier.width(14.dp))
        Txt(stringResource(R.string.book_open), T.ui, colors.ink, Modifier.weight(1f))
        Icon(Icons.Chevron, colors.ink3, 20.dp)
    }
}

@Composable
internal fun BookPickedCard(entry: BookEntry, onChange: () -> Unit, onClear: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(colors.field)
            .border(1.dp, colors.handle, shape).testTag(BookTags.PICKED),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Txt(entry.name, T.body.copy(fontWeight = FontWeight.SemiBold), colors.ink, Modifier.weight(1f).semantics { heading() })
            IconButton(Icons.Close, stringResource(R.string.send_clear_recipient), onClear)
        }
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
            Txt(evenLines(entry.address), T.uiRegular.address(), colors.ink)
            Gap(8.dp)
            BookNetworkLine(entry.chain, entry.network)
        }
        Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(1.dp).background(colors.handle))
        val changeLabel = stringResource(R.string.book_change_spoken)
        Row(
            Modifier.fillMaxWidth().heightIn(min = 52.dp)
                .clickable(role = Role.Button, onClick = onChange)
                .semantics { contentDescription = changeLabel }
                .testTag(BookTags.PICKED_CHANGE).padding(start = 16.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Txt(stringResource(R.string.book_picked_change), T.ui.copy(fontWeight = FontWeight.SemiBold), colors.accentText, Modifier.weight(1f), speak = false)
            Icon(Icons.Chevron, colors.ink3, 20.dp)
        }
    }
}

internal fun evenLines(address: String): String {
    if (address.length <= 24) return address
    val half = (address.length + 1) / 2
    return address.substring(0, half) + "\n" + address.substring(half)
}

private object EvenLinesInput : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val n = text.length
        if (n <= 24) return TransformedText(text, OffsetMapping.Identity)
        val half = (n + 1) / 2
        val out = buildAnnotatedString {
            append(text.subSequence(0, half))
            append("\n")
            append(text.subSequence(half, n))
        }
        return TransformedText(out, object : OffsetMapping {
            override fun originalToTransformed(offset: Int) = if (offset < half) offset else offset + 1
            override fun transformedToOriginal(offset: Int) = if (offset <= half) offset else offset - 1
        })
    }
}

@Composable
internal fun AddressBookWindow(
    model: AppModel,
    chain: ChainKind,
    onPick: (BookEntry) -> Unit,
    onClose: () -> Unit,
    onScan: ((onAddress: (String) -> Unit) -> Unit)? = null,
) {
    val book = model.addressBook
    val title = stringResource(R.string.book_title)
    val chainAddress = remember(chain) { book.chainAddress(chain) }
    LaunchedEffect(chain) { book.recheck(chain, chainAddress) }
    val entries by remember(chain) { book.observe(chain) }.collectAsState(emptyList())
    var query by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    if (adding) {
        BookEditorWindow(model, BookEditorMode.Manual(chain), onDone = { adding = false }, onClose = { adding = false }, onScan = onScan)
        return
    }
    ModalWindow(onDismiss = onClose) {
        Column(Modifier.fillMaxSize().background(colors.page).safeDrawingPadding().imePadding().testTag(BookTags.WINDOW).semantics { paneTitle = title }) {
            WindowBar(title, onClose, stringResource(R.string.book_close_spoken))
            Column(Modifier.padding(horizontal = 20.dp)) {
                BookNetworkLine(chain, book.network)
                Gap(16.dp)
                if (entries.isNotEmpty()) {
                    SearchField(query, { query = it }, Modifier.testTag(BookTags.SEARCH))
                    Gap(12.dp)
                }
            }
            val q = query.trim()
            val shown = if (q.isEmpty()) entries else entries.filter { it.name.contains(q, ignoreCase = true) || it.address.contains(q, ignoreCase = true) }
            if (entries.isEmpty()) {
                Column(
                    Modifier.weight(1f).fillMaxWidth().padding(horizontal = 20.dp).testTag(BookTags.EMPTY),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Box(Modifier.size(72.dp).clip(CircleShape).background(colors.sunk), contentAlignment = Alignment.Center) {
                        Icon(Icons.Book, colors.ink3, 30.dp)
                    }
                    Gap(16.dp)
                    Txt(stringResource(R.string.book_empty), T.body.copy(textAlign = TextAlign.Center), colors.ink2)
                }
            } else {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
                    if (shown.isEmpty()) {
                        Gap(24.dp)
                        Txt(stringResource(R.string.book_no_match), T.body, colors.ink2)
                    } else {
                        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(colors.sunk)) {
                            shown.forEachIndexed { i, e ->
                                if (i > 0) Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(1.dp).background(colors.line))
                                BookRow(e) { if (e.selectable) onPick(e) }
                            }
                        }
                    }
                    Gap(16.dp)
                }
            }
            Column(Modifier.padding(20.dp)) {
                PrimaryButton(stringResource(R.string.book_add), { adding = true }, Modifier.fillMaxWidth().testTag(BookTags.ADD), round = true)
            }
        }
    }
}

@Composable
private fun WindowBar(title: String, onClose: () -> Unit, closeLabel: String = stringResource(R.string.book_cancel)) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 8.dp, end = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(Icons.Close, closeLabel, onClose)
        Txt(title, T.title, colors.ink, Modifier.padding(start = 8.dp).semantics { heading() })
    }
}

@Composable
private fun SearchField(value: String, onChange: (String) -> Unit, modifier: Modifier) {
    val label = stringResource(R.string.book_search)
    Row(
        modifier.fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(999.dp)).background(colors.sunk).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Search, colors.ink3, 20.dp)
        Spacer(Modifier.width(12.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            FlickTextField(
                value, onChange,
                Modifier.fillMaxWidth().semantics { contentDescription = label },
                textStyle = T.body.copy(color = colors.ink),
                singleLine = true,
                decorationBox = { inner ->
                    Box(Modifier.fillMaxWidth().heightIn(min = 40.dp), contentAlignment = Alignment.CenterStart) {
                        if (value.isEmpty()) Txt(label, T.body, colors.ink3, maxLines = 1, speak = false)
                        inner()
                    }
                },
            )
        }
    }
}

@Composable
private fun BookRow(e: BookEntry, onTap: () -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .clickable(enabled = e.selectable, role = Role.Button, onClick = onTap)
            .testTag(BookTags.row(e.id)).padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Txt(e.name, T.body.copy(fontWeight = FontWeight.SemiBold), if (e.selectable) colors.ink else colors.ink3)
        Gap(4.dp)
        Txt(evenLines(e.address), T.uiRegular.address(), if (e.selectable) colors.ink2 else colors.ink3)
        if (!e.selectable) {
            Gap(6.dp)
            Txt(stringResource(R.string.book_suspended), T.meta, colors.warn)
        } else if (e.source == BookEntry.Source.PAYMENT) {
            Gap(6.dp)
            Txt(stringResource(R.string.book_saved_from_payment), T.meta, colors.ink2)
        }
    }
}

sealed interface BookEditorMode {
    data class Manual(val chain: ChainKind) : BookEditorMode
    data class FromPayment(val row: TxRow, val address: String, val chainAddress: String?) : BookEditorMode
}

@Composable
internal fun BookEditorWindow(
    model: AppModel,
    mode: BookEditorMode,
    onDone: (BookEntry?) -> Unit,
    onClose: () -> Unit,
    onScan: ((onAddress: (String) -> Unit) -> Unit)? = null,
) {
    val book = model.addressBook
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val chain = when (mode) {
        is BookEditorMode.Manual -> mode.chain
        is BookEditorMode.FromPayment -> mode.row.asset.chain
    }
    val network = DetailRows.network(chain, book.network)
    val fromPayment = mode is BookEditorMode.FromPayment
    var address by remember { mutableStateOf((mode as? BookEditorMode.FromPayment)?.address ?: "") }
    var name by remember { mutableStateOf("") }
    var addressError by remember { mutableStateOf<String?>(null) }
    var nameError by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    var lookAlike by remember { mutableStateOf<AddressBook.Saved.LookAlike?>(null) }
    var saving by remember { mutableStateOf(false) }
    val title = stringResource(if (fromPayment) R.string.book_save_title else R.string.book_add_title)
    val badAddress = stringResource(R.string.book_bad_address, network)
    val badChecksum = stringResource(R.string.book_bad_checksum)
    val nameEmpty = stringResource(R.string.book_name_empty)
    val nameLong = stringResource(R.string.book_name_long, AddressBookCore.checkName("x".repeat(100)).let { (it as? AddressBookCore.Name.TooLong)?.max ?: 40 })
    val nameHidden = stringResource(R.string.book_name_hidden)
    val resources = LocalResources.current
    val existingText = { n: String -> resources.getString(R.string.book_existing, n) }
    val paymentGone = stringResource(R.string.book_payment_gone)
    val setAddress = { a: String -> address = a; addressError = null; lookAlike = null; note = null }
    val nameFocus = remember { FocusRequester() }
    val filled = { a: String -> setAddress(a); if (a.isNotEmpty()) runCatching { nameFocus.requestFocus() } }

    fun save(different: Boolean) {
        if (saving) return
        saving = true
        scope.launch {
            val r = when (mode) {
                is BookEditorMode.Manual -> book.saveManual(chain, address, name, different)
                is BookEditorMode.FromPayment -> book.saveFromPayment(mode.row, mode.chainAddress, mode.address, name, different)
            }
            saving = false
            addressError = null
            nameError = null
            note = null
            when (r) {
                null -> onClose()
                is AddressBook.Saved.Added -> onDone(r.entry)
                is AddressBook.Saved.Existing -> { lookAlike = null; note = existingText(r.entry.name) }
                is AddressBook.Saved.LookAlike -> lookAlike = r
                is AddressBook.Saved.BadAddress -> addressError = if (r.check == AddressBookCore.Address.BadChecksum) badChecksum else badAddress
                is AddressBook.Saved.BadName -> nameError = when (r.check) {
                    is AddressBookCore.Name.TooLong -> nameLong
                    AddressBookCore.Name.HiddenCharacter -> nameHidden
                    else -> nameEmpty
                }
                is AddressBook.Saved.PaymentNoLongerConfirms -> note = paymentGone
            }
        }
    }

    ModalWindow(onDismiss = onClose) {
        Column(Modifier.fillMaxSize().background(colors.page).safeDrawingPadding().imePadding().semantics { paneTitle = title }) {
            WindowBar(title, onClose)
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
                BookNetworkLine(chain, book.network)
                Gap(16.dp)
                val l = lookAlike
                if (l == null) {
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(colors.sunk)) {
                        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp)) {
                            Txt(stringResource(R.string.book_address), T.meta, colors.ink2)
                            if (fromPayment) {
                                Gap(4.dp)
                                Txt(evenLines(address), T.uiRegular.address(), colors.ink, Modifier.padding(end = 8.dp).testTag(BookTags.ADDRESS))
                            } else {
                                Gap(4.dp)
                                AddressInput(
                                    address, setAddress, chain,
                                    onPaste = {
                                        val text = ctx.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString() ?: ""
                                        filled(text.trim())
                                    },
                                    onScan = onScan?.let { scan -> { scan { scanned -> filled(scanned.trim()) } } },
                                )
                            }
                        }
                        Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(1.dp).background(colors.line))
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                            Txt(stringResource(R.string.book_name), T.meta, colors.ink2)
                            NameInput(name, { name = it; nameError = null; note = null }, stringResource(R.string.book_name_hint), stringResource(R.string.book_name), Modifier.focusRequester(nameFocus))
                        }
                    }
                    addressError?.let { ErrorLine(it) }
                    nameError?.let { ErrorLine(it) }
                    Gap(16.dp)
                    Cue(stringResource(R.string.book_check_hint))
                    note?.let { Gap(12.dp); Txt(it, T.uiRegular, colors.warn) }
                } else {
                    val candidate = (AddressBookCore.checkAddress(chain, book.network, address) as? AddressBookCore.Address.Valid)?.identity ?: address
                    LookAlikeComparison(candidate, name.trim(), l.entry, l.differing)
                    Gap(16.dp)
                    Cue(stringResource(R.string.book_lookalike_cue))
                    Gap(16.dp)
                    Box(
                        Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clip(RoundedCornerShape(8.dp))
                            .clickable(enabled = !saving, role = Role.Button) { save(true) }
                            .testTag(BookTags.SAVE_DIFFERENT),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        BasicText(stringResource(R.string.book_save_different), style = T.ui.copy(color = colors.ink, fontWeight = FontWeight.SemiBold, textDecoration = TextDecoration.Underline))
                    }
                }
                Gap(16.dp)
            }
            Column(Modifier.padding(20.dp)) {
                if (lookAlike != null) {
                    PrimaryButton(stringResource(R.string.book_cancel), { lookAlike = null }, Modifier.fillMaxWidth(), round = true)
                } else {
                    val ready = name.isNotBlank() && address.isNotBlank()
                    PrimaryButton(
                        stringResource(R.string.book_save), { save(false) }, Modifier.fillMaxWidth().testTag(BookTags.SAVE),
                        enabled = !saving && ready, disabledReason = if (ready) null else nameEmpty, round = true,
                    )
                }
            }
        }
    }
}

@Composable
private fun Cue(text: String) {
    Row(Modifier.fillMaxWidth()) {
        Icon(Icons.Info, colors.ink3, 18.dp * LocalDensity.current.fontScale, Modifier.padding(top = 2.dp))
        Spacer(Modifier.width(10.dp))
        Txt(text, T.meta, colors.ink2, Modifier.weight(1f))
    }
}

@Composable
private fun AddressInput(value: String, onChange: (String) -> Unit, chain: ChainKind, onPaste: () -> Unit, onScan: (() -> Unit)?) {
    val label = stringResource(R.string.book_address)
    val filled = value.isNotEmpty()
    val density = LocalDensity.current
    var textHeight by remember { mutableStateOf(0) }
    Row(
        Modifier.fillMaxWidth().then(if (filled) Modifier else Modifier.heightIn(min = 48.dp)),
        verticalAlignment = if (filled) Alignment.Top else Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f).onSizeChanged { textHeight = it.height }, contentAlignment = Alignment.CenterStart) {
            FlickTextField(
                value, onChange,
                Modifier.fillMaxWidth().semantics { contentDescription = label }.testTag(BookTags.ADDRESS),
                textStyle = T.uiRegular.address().copy(color = colors.ink),
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
                visualTransformation = EvenLinesInput,
                decorationBox = { inner ->
                    Box(Modifier.fillMaxWidth().then(if (filled) Modifier else Modifier.heightIn(min = 40.dp)), contentAlignment = Alignment.CenterStart) {
                        if (value.isEmpty()) Txt(addressHint(chain), T.body, colors.ink3, maxLines = 1, speak = false)
                        inner()
                    }
                },
            )
        }
        if (value.isEmpty()) {
            Spacer(Modifier.width(8.dp))
            Box(Modifier.testTag(BookTags.PASTE)) { PastePill(onPaste) }
            if (onScan != null) {
                Spacer(Modifier.width(4.dp))
                ScanButton(onScan)
            }
        } else {
            Box(Modifier.height(with(density) { textHeight.toDp() }).wrapContentHeight(unbounded = true).testTag(BookTags.CLEAR)) {
                IconButton(Icons.Close, stringResource(R.string.send_clear_recipient), { onChange("") }, tint = colors.ink2)
            }
        }
    }
}

private fun addressHint(chain: ChainKind): String = when (chain) {
    ChainKind.ETH, ChainKind.BNB -> "0x"
    ChainKind.TRON -> "T"
    else -> ""
}

@Composable
private fun NameInput(value: String, onChange: (String) -> Unit, hint: String, label: String, modifier: Modifier = Modifier) {
    var field by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    if (field.text != value) field = TextFieldValue(value, TextRange(value.length))
    FlickTextField(
        field, { next -> field = next; if (next.text != value) onChange(next.text) },
        modifier.fillMaxWidth().semantics { contentDescription = label }.testTag(BookTags.NAME),
        textStyle = T.body.copy(color = colors.ink),
        singleLine = true,
        decorationBox = { inner ->
            Box(Modifier.fillMaxWidth().heightIn(min = 40.dp), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) Txt(hint, T.body, colors.ink3, maxLines = 1, speak = false)
                inner()
            }
        },
    )
}

@Composable
internal fun LookAlikeComparison(candidate: String, newName: String, saved: BookEntry, differing: List<Int>) {
    val spoken = stringResource(R.string.book_lookalike_spoken, saved.name, differing.size)
    val at = differing.toSet()
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(colors.dangerSoft).padding(16.dp).testTag(BookTags.LOOKALIKE),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(Modifier.clearAndSetSemantics { contentDescription = spoken; heading() }, verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Alert, colors.danger, 22.dp * LocalDensity.current.fontScale)
            Spacer(Modifier.width(10.dp))
            Txt(stringResource(R.string.book_lookalike_title, saved.name), T.body.copy(fontWeight = FontWeight.SemiBold), colors.danger, speak = false)
        }
        Column(Modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            NamedLabel(stringResource(R.string.book_lookalike_new), newName)
            Marked(candidate, at)
        }
        Column(Modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            NamedLabel(stringResource(R.string.book_lookalike_saved), saved.name)
            Marked(saved.identity, at)
        }
    }
}

@Composable
private fun NamedLabel(role: String, name: String) {
    val text = buildAnnotatedString {
        pushStyle(SpanStyle(color = colors.ink2)); append(role); pop()
        if (name.isNotEmpty()) {
            pushStyle(SpanStyle(color = colors.ink2)); append(" · "); pop()
            pushStyle(SpanStyle(color = colors.ink, fontWeight = FontWeight.SemiBold)); append(name); pop()
        }
    }
    BasicText(text, style = T.meta)
}

@Composable
private fun Marked(address: String, differing: Set<Int>) {
    val at = if (differing.isEmpty()) emptySet() else (differing.min()..differing.max()).toSet()
    val half = if (address.length > 24) (address.length + 1) / 2 else -1
    val shown = at.map { if (half in 0..it) it + 1 else it }
    val style = T.uiRegular.address().copy(color = colors.ink)
    val strong = if (colors.page.luminance() < 0.5f) Color.White else colors.ink
    val text = buildAnnotatedString {
        address.forEachIndexed { i, ch ->
            if (i == half) append("\n")
            if (i in at) { pushStyle(SpanStyle(color = strong, fontWeight = FontWeight.Bold, background = colors.danger.copy(alpha = 0.16f))); append(ch); pop() } else append(ch)
        }
    }
    val density = LocalDensity.current
    val stroke = remember(density) { Stroke(width = with(density) { 0.9.dp.toPx() }) }
    val overlay = buildAnnotatedString {
        address.forEachIndexed { i, ch ->
            if (i == half) append("\n")
            val s = if (i in at) SpanStyle(color = strong, fontWeight = FontWeight.Bold, drawStyle = stroke) else SpanStyle(color = Color.Transparent)
            pushStyle(s); append(ch); pop()
        }
    }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val line = colors.danger
    Box(
        Modifier.drawBehind {
            val l = layout ?: return@drawBehind
            val thick = 2.dp.toPx()
            val gap = 3.dp.toPx()
            for (o in shown) {
                if (o >= l.layoutInput.text.length) continue
                val box = l.getBoundingBox(o)
                val y = l.getLineBaseline(l.getLineForOffset(o)) + gap
                drawRect(line, Offset(box.left, y), Size(box.width, thick))
            }
        },
    ) {
        BasicText(text, style = style, onTextLayout = { layout = it })
        BasicText(overlay, Modifier.clearAndSetSemantics {}, style = style)
    }
}

internal class BookDetailUi(val name: String?, val save: (() -> Unit)?)

@Composable
internal fun rememberBookDetail(model: AppModel, t: TxRow, address: String): BookDetailUi {
    val book = model.addressBook
    val chain = t.asset.chain
    val chainAddress = remember(chain) { book.chainAddress(chain) }
    val entries by remember(chain) { book.observe(chain) }.collectAsState(emptyList())
    val identity = remember(chain, address, book.network) { (AddressBookCore.checkAddress(chain, book.network, address) as? AddressBookCore.Address.Valid)?.identity }
    val saved = entries.firstOrNull { it.selectable && identity != null && it.identity == identity }
    val offer by androidx.compose.runtime.produceState<AddressBookModel.DetailOffer>(
        AddressBookModel.DetailOffer.None, t.id, t.status, t.updatedAt, entries,
    ) { value = if (t.direction == Direction.OUT) book.detailOffer(t, chainAddress) else AddressBookModel.DetailOffer.None }
    var editing by remember { mutableStateOf<String?>(null) }
    editing?.let { a ->
        BookEditorWindow(model, BookEditorMode.FromPayment(t, a, chainAddress), onDone = { editing = null }, onClose = { editing = null })
    }
    return when (val o = offer) {
        is AddressBookModel.DetailOffer.Save -> BookDetailUi(saved?.name, { editing = o.address })
        is AddressBookModel.DetailOffer.Saved -> BookDetailUi(saved?.name ?: o.entry.name, null)
        AddressBookModel.DetailOffer.None -> BookDetailUi(saved?.name, null)
    }
}

@Composable
internal fun BookSaveRow(onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.Button, onClick = onClick)
            .testTag(BookTags.SAVE_FROM_SENT).padding(start = 12.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Plus, colors.accentText, 22.dp)
        Spacer(Modifier.width(12.dp))
        Txt(stringResource(R.string.book_save_from_sent), T.ui.copy(fontWeight = FontWeight.SemiBold), colors.accentText)
    }
}
