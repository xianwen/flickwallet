package app.flickwallet.screens

import android.content.ClipboardManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.BasicText
import app.flickwallet.R
import app.flickwallet.core.AddressBookCore
import app.flickwallet.core.ChainKind
import app.flickwallet.data.store.AddressBook
import app.flickwallet.data.store.BookEntry
import app.flickwallet.data.store.TxRow
import app.flickwallet.model.AppModel
import app.flickwallet.model.DetailRows
import app.flickwallet.ui.FlickTextField
import app.flickwallet.ui.Gap
import app.flickwallet.ui.ModalWindow
import app.flickwallet.ui.PrimaryButton
import app.flickwallet.ui.SecondaryButton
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
    const val PASTE = "book-editor-paste"
    fun row(id: Long) = "book-row-$id"
}

@Composable
internal fun BookLink(onClick: () -> Unit) {
    val label = stringResource(R.string.book_open)
    Box(
        Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clip(RoundedCornerShape(8.dp))
            .clickable(role = Role.Button, onClick = onClick).testTag(BookTags.OPEN).padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center,
    ) { Txt(label, T.ui.copy(fontWeight = FontWeight.SemiBold), colors.accentText) }
}

@Composable
internal fun BookPickedCard(entry: BookEntry, onChange: () -> Unit, onClear: () -> Unit) {
    val network = DetailRows.network(entry.chain, entry.network)
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(colors.field)
            .border(1.dp, colors.handle, RoundedCornerShape(14.dp)).testTag(BookTags.PICKED)
            .padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Txt(entry.name, T.body.copy(fontWeight = FontWeight.SemiBold), colors.ink, Modifier.weight(1f).semantics { heading() })
            val changeLabel = stringResource(R.string.book_change_spoken)
            Box(
                Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clip(RoundedCornerShape(8.dp))
                    .clickable(role = Role.Button, onClick = onChange).semantics { contentDescription = changeLabel }.padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center,
            ) { Txt(stringResource(R.string.book_picked_change), T.ui.copy(fontWeight = FontWeight.SemiBold), colors.accentText, speak = false) }
            app.flickwallet.ui.IconButton(app.flickwallet.ui.Icons.Close, stringResource(R.string.send_clear_recipient), onClear)
        }
        Column(Modifier.padding(end = 12.dp)) {
            Txt(evenLines(entry.address), T.uiRegular.address(), colors.ink)
            Gap(4.dp)
            Txt(network, T.meta, colors.ink2)
        }
    }
}

internal fun evenLines(address: String): String {
    if (address.length <= 24) return address
    val half = (address.length + 1) / 2
    return address.substring(0, half) + "\n" + address.substring(half)
}

@Composable
internal fun AddressBookWindow(model: AppModel, chain: ChainKind, onPick: (BookEntry) -> Unit, onClose: () -> Unit) {
    val book = model.addressBook
    val title = stringResource(R.string.book_title)
    val chainAddress = remember(chain) { book.chainAddress(chain) }
    LaunchedEffect(chain) { book.recheck(chain, chainAddress) }
    val entries by remember(chain) { book.observe(chain) }.collectAsState(emptyList())
    var query by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    if (adding) {
        BookEditorWindow(model, BookEditorMode.Manual(chain), onDone = { adding = false }, onClose = { adding = false })
        return
    }
    ModalWindow(onDismiss = onClose) {
        Column(Modifier.fillMaxSize().background(colors.page).safeDrawingPadding().imePadding().testTag(BookTags.WINDOW).semantics { paneTitle = title }) {
            WindowBar(title, onClose, stringResource(R.string.book_close_spoken))
            Column(Modifier.padding(horizontal = 20.dp)) {
                Txt(stringResource(R.string.book_network, DetailRows.network(chain, book.network)), T.uiRegular, colors.ink2)
                Gap(12.dp)
                if (entries.isNotEmpty()) {
                    BoxField(query, { query = it }, stringResource(R.string.book_search), stringResource(R.string.book_search), Modifier.testTag(BookTags.SEARCH), address = false)
                    Gap(12.dp)
                }
            }
            val q = query.trim()
            val shown = if (q.isEmpty()) entries else entries.filter { it.name.contains(q, ignoreCase = true) || it.address.contains(q, ignoreCase = true) }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
                if (entries.isEmpty()) {
                    Gap(24.dp)
                    Txt(stringResource(R.string.book_empty), T.body, colors.ink)
                } else if (shown.isEmpty()) {
                    Gap(24.dp)
                    Txt(stringResource(R.string.book_no_match), T.body, colors.ink2)
                }
                for (e in shown) { BookRow(e) { if (e.selectable) onPick(e) }; Gap(12.dp) }
                Gap(16.dp)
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
        app.flickwallet.ui.IconButton(app.flickwallet.ui.Icons.Close, closeLabel, onClose)
        Txt(title, T.title, colors.ink, Modifier.padding(start = 8.dp).semantics { heading() })
    }
}

@Composable
private fun BookRow(e: BookEntry, onTap: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(colors.sunk)
            .clickable(enabled = e.selectable, role = Role.Button, onClick = onTap)
            .testTag(BookTags.row(e.id)).padding(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Txt(e.name, T.body.copy(fontWeight = FontWeight.SemiBold), if (e.selectable) colors.ink else colors.ink3)
            Gap(6.dp)
            Txt(evenLines(e.address), T.uiRegular.address(), if (e.selectable) colors.ink else colors.ink3)
            if (!e.selectable) {
                Gap(6.dp)
                Txt(stringResource(R.string.book_suspended), T.meta, colors.warn)
            } else if (e.source == BookEntry.Source.PAYMENT) {
                Gap(6.dp)
                Txt(stringResource(R.string.book_saved_from_payment), T.meta, colors.ink2)
            }
        }
        if (e.selectable) app.flickwallet.ui.Icon(app.flickwallet.ui.Icons.Chevron, colors.ink3, 20.dp, Modifier.padding(start = 8.dp))
    }
}

sealed interface BookEditorMode {
    data class Manual(val chain: ChainKind) : BookEditorMode
    data class FromPayment(val row: TxRow, val address: String, val chainAddress: String?) : BookEditorMode
}

@Composable
internal fun BookEditorWindow(model: AppModel, mode: BookEditorMode, onDone: (BookEntry?) -> Unit, onClose: () -> Unit) {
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
                Txt(stringResource(R.string.book_network, network), T.uiRegular, colors.ink2)
                Gap(16.dp)
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Txt(stringResource(R.string.book_address), T.uiRegular, colors.ink2, Modifier.weight(1f))
                    if (!fromPayment && address.isEmpty()) {
                        Box(
                            Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button) {
                                val text = ctx.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString() ?: ""
                                address = text.trim(); addressError = null; lookAlike = null; note = null
                            }.testTag(BookTags.PASTE),
                            contentAlignment = Alignment.CenterEnd,
                        ) { Txt(stringResource(R.string.action_paste), T.ui.copy(fontWeight = FontWeight.SemiBold), colors.accentText) }
                    }
                }
                if (fromPayment) {
                    Txt(address, T.body.address(), colors.ink, Modifier.testTag(BookTags.ADDRESS))
                } else {
                    BoxField(address, { address = it; addressError = null; lookAlike = null; note = null }, stringResource(R.string.book_address), stringResource(R.string.book_address), Modifier.testTag(BookTags.ADDRESS), address = true)
                }
                addressError?.let { ErrorLine(it) }
                Gap(16.dp)
                Txt(stringResource(R.string.book_name), T.uiRegular, colors.ink2)
                Gap(8.dp)
                BoxField(name, { name = it; nameError = null; note = null }, stringResource(R.string.book_name_hint), stringResource(R.string.book_name), Modifier.testTag(BookTags.NAME), address = false)
                nameError?.let { ErrorLine(it) }
                if (lookAlike == null) {
                    Gap(16.dp)
                    Txt(stringResource(R.string.book_check_hint), T.uiRegular, colors.ink2)
                    Gap(8.dp)
                    Txt(stringResource(if (fromPayment) R.string.book_payment_identity else R.string.book_label_not_proof), T.meta, colors.ink2)
                }
                note?.let { Gap(12.dp); Txt(it, T.uiRegular, colors.warn) }
                lookAlike?.let { l ->
                    Gap(16.dp)
                    val candidate = if (fromPayment) address else (AddressBookCore.checkAddress(chain, book.network, address) as? AddressBookCore.Address.Valid)?.display ?: address
                    LookAlikeComparison(candidate, l.entry, l.differing)
                }
                Gap(16.dp)
            }
            Column(Modifier.padding(20.dp)) {
                if (lookAlike != null) {
                    SecondaryButton(stringResource(R.string.book_save_different), { save(true) }, Modifier.fillMaxWidth().testTag(BookTags.SAVE_DIFFERENT), enabled = !saving)
                    Gap(8.dp)
                    PrimaryButton(stringResource(R.string.book_cancel), onClose, Modifier.fillMaxWidth(), round = true)
                } else {
                    PrimaryButton(stringResource(R.string.book_save), { save(false) }, Modifier.fillMaxWidth().testTag(BookTags.SAVE), enabled = !saving, round = true)
                }
            }
        }
    }
}

@Composable
internal fun LookAlikeComparison(candidate: String, saved: BookEntry, differing: List<Int>) {
    val spoken = stringResource(R.string.book_lookalike_spoken, saved.name, differing.size)
    val at = differing.toSet()
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(colors.dangerSoft).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.semantics(mergeDescendants = true) { contentDescription = spoken }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Txt(stringResource(R.string.book_lookalike_title), T.body.copy(fontWeight = FontWeight.SemiBold), colors.danger, speak = false)
            Txt(stringResource(R.string.book_lookalike_body, saved.name), T.uiRegular, colors.ink, speak = false)
        }
        Column(Modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Txt(stringResource(R.string.book_lookalike_new), T.meta, colors.ink2)
            Marked(candidate, at)
        }
        Column(Modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Txt(stringResource(R.string.book_lookalike_saved, saved.name), T.meta, colors.ink2)
            Marked(saved.address, at)
        }
    }
}

@Composable
private fun Marked(address: String, at: Set<Int>) {
    val text = buildAnnotatedString {
        address.forEachIndexed { i, ch ->
            if (i in at) {
                pushStyle(SpanStyle(color = colors.danger, fontWeight = FontWeight.Bold, textDecoration = TextDecoration.Underline))
                append(ch)
                pop()
            } else {
                append(ch)
            }
        }
    }
    BasicText(text, style = T.body.address().copy(color = colors.ink))
}

@Composable
private fun BoxField(value: String, onChange: (String) -> Unit, hint: String, label: String, modifier: Modifier, address: Boolean) {
    Box(
        modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(12.dp)).background(colors.sunk).padding(horizontal = 16.dp, vertical = 8.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        FlickTextField(
            value, onChange,
            Modifier.fillMaxWidth().semantics { contentDescription = label },
            textStyle = (if (address) T.body.address() else T.body).copy(color = colors.ink),
            keyboardOptions = if (address) KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password) else KeyboardOptions.Default,
            decorationBox = { inner ->
                Box(Modifier.fillMaxWidth().heightIn(min = 40.dp), contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) Txt(hint, T.body, colors.ink3, maxLines = 1, speak = false)
                    inner()
                }
            },
        )
    }
}

@Composable
internal fun BookDetailOffer(model: AppModel, t: TxRow) {
    val book = model.addressBook
    val chain = t.asset.chain
    val chainAddress = remember(chain) { book.chainAddress(chain) }
    val entries by remember(chain) { book.observe(chain) }.collectAsState(emptyList())
    val offer by androidx.compose.runtime.produceState<app.flickwallet.model.AddressBookModel.DetailOffer>(
        app.flickwallet.model.AddressBookModel.DetailOffer.None, t.id, t.status, t.updatedAt, entries,
    ) { value = book.detailOffer(t, chainAddress) }
    var editing by remember { mutableStateOf<String?>(null) }
    when (val o = offer) {
        is app.flickwallet.model.AddressBookModel.DetailOffer.Save -> app.flickwallet.ui.Section {
            Gap(8.dp)
            SecondaryButton(stringResource(R.string.book_save_from_sent), { editing = o.address }, Modifier.testTag(BookTags.SAVE_FROM_SENT))
        }
        is app.flickwallet.model.AddressBookModel.DetailOffer.Saved -> app.flickwallet.ui.Section {
            Gap(8.dp)
            Txt(stringResource(R.string.book_saved_as, o.entry.name), T.uiRegular, colors.ink2)
        }
        app.flickwallet.model.AddressBookModel.DetailOffer.None -> {}
    }
    editing?.let { a ->
        BookEditorWindow(model, BookEditorMode.FromPayment(t, a, chainAddress), onDone = { editing = null }, onClose = { editing = null })
    }
}
