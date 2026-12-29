package app.flickwallet.screens

import androidx.compose.ui.res.stringResource
import app.flickwallet.R
import android.app.Activity
import android.content.ClipboardManager
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextGeometricTransform
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import app.flickwallet.core.FlickCore
import app.flickwallet.model.AppModel
import app.flickwallet.model.ImportPhrase
import app.flickwallet.model.PhraseMask
import app.flickwallet.model.WalletOnboarding
import app.flickwallet.nav.Nav
import app.flickwallet.nav.Route
import app.flickwallet.ui.CaretBand
import app.flickwallet.ui.FlickColors
import app.flickwallet.ui.FlickTextField
import app.flickwallet.ui.Gap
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
import app.flickwallet.ui.fieldBox

object ImportTags {
    const val FIELD = "import-field"
    const val MESSAGE = "import-message"
    const val COUNTER = "import-counter"
    const val STRIP = "import-strip"
    const val PASTE = "import-paste"
    const val ADD_ACCOUNT = "import-add-account"
    const val IMPORT = "import-import"
    const val SCROLL = "import-scroll"

    fun chip(i: Int) = "${PhraseTags.PREFIX}import-chip:$i"
}

private val CHIP_H = 40.dp
private val CHIP_ROW = 48.dp
private val CHIP_SIDE = 11.dp
private val CHIP_NUM_GAP = 7.dp
private val CHIP_GAP = 8.dp
private const val NBSP = ' '

@Composable
fun ImportScreen(nav: Nav, model: AppModel, activity: Activity) {
    var field by remember { mutableStateOf(TextFieldValue("")) }
    var focused by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val step by model.importStep.collectAsStateWithLifecycle()
    val importing = step == WalletOnboarding.ImportStep.Checking || step == WalletOnboarding.ImportStep.Committing
    var saveError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val wordlist = remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(Unit) { wordlist.value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { FlickCore.wordlist } }
    val wordSet = remember(wordlist.value) { wordlist.value.toHashSet() }
    val parsed = remember(field.text, wordSet) { ImportPhrase.parse(field.text, wordSet) }
    val groups by model.walletGroups.collectAsStateWithLifecycle()

    var checked by remember { mutableStateOf<Pair<List<String>, AppModel.PhraseState>?>(null) }
    LaunchedEffect(parsed.counted, parsed.ready) {
        if (parsed.ready) checked = parsed.counted to model.checkPhrase(parsed.counted)
    }
    val state = checked?.takeIf { parsed.ready && it.first == parsed.counted }?.second
    val duplicate = (state as? AppModel.PhraseState.Duplicate)?.wallet

    fun clearPastedClip() = model.clearImportPastedClip()

    fun doImport() {
        busy = true
        saveError = null
        val words = parsed.counted
        scope.launch {
            try {
                if (model.importPhrase(words.joinToString(" ")) != AppModel.ImportResult.Ok) return@launch
                when (val s = model.savePending(activity)) {
                    AppModel.SaveResult.Ok -> model.startImport()
                    AppModel.SaveResult.Cancelled -> model.discardPending()
                    is AppModel.SaveResult.Failed -> {
                        model.discardPending()
                        saveError = s.message
                    }
                }
            } finally {
                busy = false
            }
        }
    }

    fun addAccount(groupId: Long) {
        busy = true
        scope.launch {
            try {
                var r = model.addAccount(groupId)
                if (r == AppModel.AccountAdd.NeedsAuth) r = model.addAccountWithAuth(activity, groupId)
                if (r is AppModel.AccountAdd.Added) {
                    clearPastedClip()
                    nav.reset(Route.Home)
                }
            } finally {
                busy = false
            }
        }
    }

    val flag = parsed.firstFlag
    val invalid = state == AppModel.PhraseState.Invalid
    val message: Pair<String, Boolean>? = when {
        flag != null -> stringResource(R.string.import_check_word, flag + 1) to true
        invalid -> stringResource(R.string.import_invalid) to true
        duplicate != null -> stringResource(R.string.import_already_added, groups.firstOrNull { it.id == duplicate.groupId }?.name ?: duplicate.name) to false
        else -> saveError?.let { it to true }
    }
    LaunchedEffect(step) {
        when (val st = step) {
            WalletOnboarding.ImportStep.Confirm -> {
                clearPastedClip()
                if (nav.top is Route.Import) nav.push(Route.ImportConfirm)
            }
            is WalletOnboarding.ImportStep.Opened -> {
                clearPastedClip()
                if (model.takeImportOpened() != null) nav.reset(Route.Home)
            }
            is WalletOnboarding.ImportStep.Failed -> {
                saveError = st.message
                model.consumeImportStep(st)
            }
            WalletOnboarding.ImportStep.Refused -> model.consumeImportStep(WalletOnboarding.ImportStep.Refused)
            else -> Unit
        }
    }
    fun back() {
        when (step) {
            WalletOnboarding.ImportStep.Checking -> {
                model.abandonImportCheck()
                model.forgetPastedPhrase()
                nav.back()
            }
            WalletOnboarding.ImportStep.Committing -> Unit
            else -> {
                model.forgetPastedPhrase()
                nav.back()
            }
        }
    }
    Screen(pane = stringResource(R.string.welcome_import), onBack = { back() }, scroll = false) {
        Section {
            Heading(stringResource(R.string.welcome_import))
            Gap(12.dp)
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(horizontal = Shapes.gutter)) {
            val minH = if (maxHeight < 140.dp) maxHeight else 140.dp
            ChipField(
                value = field,
                onValueChange = {
                    field = ImportPhrase.normalize(it)
                    saveError = null
                },
                parsed = parsed,
                focused = focused,
                onFocus = { focused = it },
                danger = flag != null || invalid,
                message = message,
                counter = ImportPhrase.counter(parsed.counted.size),
                modifier = Modifier.fillMaxWidth().heightIn(min = minH),
            )
        }
        Box(Modifier.fillMaxWidth().padding(horizontal = Shapes.gutter, vertical = if (focused) 8.dp else 16.dp)) {
            val bm = Modifier.fillMaxWidth()
            when {
                field.text.isEmpty() -> PrimaryButton(stringResource(R.string.action_paste), {
                    val cm = activity.getSystemService(ClipboardManager::class.java)
                    val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(activity)?.toString().orEmpty()
                    val v = ImportPhrase.pasted(clip)
                    field = v
                    model.notePastedPhrase(v.text)
                }, bm.testTag(ImportTags.PASTE), icon = Icons.Paste)
                duplicate?.groupId != null -> PrimaryButton(stringResource(R.string.import_add_account), { addAccount(duplicate.groupId!!) }, bm.testTag(ImportTags.ADD_ACCOUNT), enabled = !busy)
                else -> PrimaryButton(stringResource(R.string.import_import), { doImport() }, bm.testTag(ImportTags.IMPORT), enabled = state == AppModel.PhraseState.Valid && !busy && !importing)
            }
        }
        if (focused) {
            val editing = ImportPhrase.editing(parsed, field.selection.end)
            val word = editing?.let { parsed.words[it] }
            SuggestionStrip(ImportPhrase.suggestions(word, wordlist.value, wordSet)) { s ->
                if (editing != null) field = ImportPhrase.choose(field, parsed, editing, s)
            }
        }
        Spacer(Modifier.fillMaxWidth().navigationBarsPadding())
    }
}

private class ChipStyles(
    val number: SpanStyle,
    val numberFlagged: SpanStyle,
    val pad: SpanStyle,
    val numGap: SpanStyle,
    val gap: SpanStyle,
    val chipH: Dp,
    val rowH: Dp,
    val textLinePx: Float,
)

@Composable
private fun rememberChipStyles(base: TextStyle, c: FlickColors): ChipStyles {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(base, c, density) {
        fun advance(ch: Char): Float = measurer.measure(AnnotatedString("x${ch}x"), base).getBoundingBox(1).width.coerceAtLeast(1f)
        val nb = advance(NBSP)
        val sp = advance(' ')
        fun stretch(target: Dp, w: Float) = SpanStyle(textGeometricTransform = TextGeometricTransform(scaleX = with(density) { target.toPx() } / w))
        val natural = with(density) { measurer.measure(AnnotatedString("Ag"), base).size.height.toDp() }
        val textLinePx = measurer.measure(AnnotatedString("Ag"), base.copy(lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None))).size.height.toFloat()
        val chipH = maxOf(CHIP_H, natural + 8.dp)
        ChipStyles(
            number = SpanStyle(color = c.ink2, fontSize = T.meta.fontSize),
            numberFlagged = SpanStyle(color = c.danger, fontSize = T.meta.fontSize),
            pad = stretch(CHIP_SIDE, nb),
            numGap = stretch(CHIP_NUM_GAP, nb),
            gap = stretch(CHIP_GAP, sp),
            chipH = chipH,
            rowH = chipH + (CHIP_ROW - CHIP_H),
            textLinePx = textLinePx,
        )
    }
}

internal class ChipText(val source: String, val text: AnnotatedString, private val o2t: IntArray, private val t2o: IntArray, val chips: Map<Int, IntRange>) : OffsetMapping {
    override fun originalToTransformed(offset: Int) = o2t[offset.coerceIn(0, o2t.lastIndex)]
    override fun transformedToOriginal(offset: Int) = t2o[offset.coerceIn(0, t2o.lastIndex)]

    companion object {
        fun build(source: String, p: ImportPhrase.Parsed, styles: ChipStylesView, mask: Boolean): ChipText {
            val b = AnnotatedString.Builder()
            val o2t = IntArray(source.length + 1)
            val t2o = ArrayList<Int>(source.length * 2)
            val chips = HashMap<Int, IntRange>()
            fun emit(s: String, origin: Int, style: SpanStyle?) {
                val at = b.length
                b.append(s)
                if (style != null) b.addStyle(style, at, b.length)
                repeat(s.length) { t2o += origin }
            }
            p.tokens.forEachIndexed { i, t ->
                val word = source.substring(t.start, t.end).let { if (mask) PhraseMask.bullets(it) else it }
                if (!t.complete) {
                    for (k in t.start until t.end) {
                        o2t[k] = b.length
                        emit(word[k - t.start].toString(), k, null)
                    }
                    o2t[t.end] = b.length
                    return@forEachIndexed
                }
                val start = b.length
                emit(NBSP.toString(), t.start, styles.pad)
                emit("${i + 1}", t.start, if (i in p.flagged) styles.numberFlagged else styles.number)
                emit(NBSP.toString(), t.start, styles.numGap)
                for (k in t.start until t.end) {
                    o2t[k] = b.length
                    emit(word[k - t.start].toString(), k, null)
                }
                o2t[t.end] = b.length
                emit(NBSP.toString(), t.end, styles.pad)
                chips[i] = start until b.length
                emit(" ", t.end + 1, styles.gap)
                o2t[t.end + 1] = b.length
            }
            if (p.tokens.isEmpty()) o2t[source.length] = 0
            t2o += source.length
            return ChipText(source, b.toAnnotatedString(), o2t, t2o.toIntArray(), chips)
        }
    }
}

internal class ChipStylesView(val number: SpanStyle, val numberFlagged: SpanStyle, val pad: SpanStyle, val numGap: SpanStyle, val gap: SpanStyle)

private class ChipTransformation(private val chips: ChipText) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText =
        if (text.text == chips.source) TransformedText(chips.text, chips) else TransformedText(text, OffsetMapping.Identity)
}

@Composable
private fun ChipField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    parsed: ImportPhrase.Parsed,
    focused: Boolean,
    onFocus: (Boolean) -> Unit,
    danger: Boolean,
    message: Pair<String, Boolean>?,
    counter: String?,
    modifier: Modifier,
) {
    val c = colors
    val density = LocalDensity.current
    val phraseLabel = stringResource(R.string.recovery_phrase)
    val base = T.uiRegular.copy(color = c.ink)
    val styles = rememberChipStyles(base, c)
    val view = remember(styles) { ChipStylesView(styles.number, styles.numberFlagged, styles.pad, styles.numGap, styles.gap) }
    val mask = PhraseMask.active
    val chipText = remember(value.text, parsed, view, mask) { ChipText.build(value.text, parsed, view, mask) }
    val transformation = remember(chipText) { ChipTransformation(chipText) }
    val lineStyle = base.copy(
        lineHeight = with(density) { styles.rowH.toSp() },
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
    )
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val scroll = rememberScrollState()
    val focus = remember { FocusRequester() }
    val bring = remember { BringIntoViewRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }

    fun chipRect(l: TextLayoutResult, i: Int): Rect? {
        val r = chipText.chips[i] ?: return null
        if (r.last >= l.layoutInput.text.length) return null
        val line = l.getLineForOffset(r.first)
        return Rect(l.getBoundingBox(r.first).left, l.getLineTop(line), l.getBoundingBox(r.last).right, l.getLineBottom(line))
    }
    LaunchedEffect(value.text, value.selection, layout) {
        val l = layout ?: return@LaunchedEffect
        if (l.layoutInput.text.text != chipText.text.text) return@LaunchedEffect
        val editing = ImportPhrase.editing(parsed, value.selection.end)
        val target = editing?.let { chipRect(l, it) } ?: run {
            val off = chipText.originalToTransformed(value.selection.end)
            val line = l.getLineForOffset(off)
            Rect(0f, l.getLineTop(line), 1f, l.getLineBottom(line))
        }
        bring.bringIntoView(target)
    }
    LaunchedEffect(parsed.firstFlag, layout) {
        val l = layout ?: return@LaunchedEffect
        val f = parsed.firstFlag ?: return@LaunchedEffect
        chipRect(l, f)?.let { bring.bringIntoView(it) }
    }

    val linePx = layout?.takeIf { it.lineCount > 0 }?.let { it.getLineBottom(0) - it.getLineTop(0) }
        ?: with(density) { styles.rowH.toPx() }
    val caretBand = remember(linePx, styles.textLinePx) { CaretBand(linePx, styles.textLinePx) }

    val thumb = c.lineStrong
    Column(
        modifier.fieldBox(focused, danger, c).padding(start = 12.dp, top = 12.dp, end = 12.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(
            Modifier.weight(1f, fill = false).fillMaxWidth()
                .drawWithContent {
                    drawContent()
                    drawThumb(scroll, thumb)
                }
                .testTag(ImportTags.SCROLL)
                .verticalScroll(scroll),
        ) {
            Box(Modifier.fillMaxWidth().bringIntoViewRequester(bring)) {
                FlickTextField(
                    value,
                    onValueChange,
                    Modifier.fillMaxWidth().focusRequester(focus).onFocusChanged { onFocus(it.isFocused) }
                        .testTag(ImportTags.FIELD)
                        .semantics {
                            contentDescription = phraseLabel
                            if (message != null && message.second) error(message.first)
                        }
                        .drawBehind { layout?.let { drawChips(it, chipText, parsed, styles, c) } },
                    textStyle = lineStyle,
                    visualTransformation = transformation,
                    onTextLayout = { layout = it },
                    caretBand = caretBand,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false,
                        keyboardType = KeyboardType.Password, imeAction = ImeAction.Done,
                    ),
                    decorationBox = { inner ->
                        Box {
                            if (value.text.isEmpty()) Txt(stringResource(R.string.import_hint), lineStyle, c.ink2)
                            inner()
                        }
                    },
                )
                layout?.takeIf { it.layoutInput.text.text == chipText.text.text }?.let { l ->
                    chipText.chips.keys.sorted().forEach { i ->
                        val r = chipRect(l, i) ?: return@forEach
                        val word = parsed.words[i].let { if (mask) PhraseMask.bullets(it) else it }
                        val said = stringResource(R.string.phrase_word_spoken, i + 1, word)
                        Box(
                            Modifier.offset { IntOffset(r.left.toInt(), r.top.toInt()) }
                                .size(with(density) { r.width.toDp() }, with(density) { r.height.toDp() })
                                .testTag(ImportTags.chip(i))
                                .semantics { contentDescription = said },
                        )
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).testTag(ImportTags.MESSAGE).semantics { liveRegion = LiveRegionMode.Assertive },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (message != null) {
                    if (message.second) {
                        Icon(Icons.Alert, c.danger, 20.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    Txt(message.first, T.uiRegular, if (message.second) c.danger else c.ink2)
                }
            }
            if (counter != null) Txt(counter, T.meta, c.ink2, Modifier.padding(start = 8.dp).testTag(ImportTags.COUNTER))
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawChips(l: TextLayoutResult, t: ChipText, p: ImportPhrase.Parsed, s: ChipStyles, c: FlickColors) {
    if (l.layoutInput.text.text != t.text.text) return
    val h = s.chipH.toPx()
    val radius = CornerRadius(Shapes.input.toPx())
    for ((i, r) in t.chips) {
        val line = l.getLineForOffset(r.first)
        val mid = (l.getLineTop(line) + l.getLineBottom(line)) / 2f
        val left = l.getBoundingBox(r.first).left
        val right = l.getBoundingBox(r.last).right
        val top = Offset(left, mid - h / 2f)
        val size = Size(right - left, h)
        val flagged = i in p.flagged
        drawRoundRect(if (flagged) c.dangerSoft else c.mutedBg, top, size, radius)
        if (flagged) {
            val w = 2.dp.toPx()
            drawRoundRect(c.danger, Offset(top.x + w / 2, top.y + w / 2), Size(size.width - w, size.height - w), CornerRadius(radius.x - w / 2), style = Stroke(w))
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawThumb(scroll: ScrollState, color: Color) {
    val max = scroll.maxValue
    if (max <= 0 || max == Int.MAX_VALUE) return
    val view = size.height
    val total = view + max
    val h = (view * view / total).coerceAtLeast(24.dp.toPx())
    val y = (view - h) * scroll.value / max
    val w = 3.dp.toPx()
    drawRoundRect(color, Offset(size.width + 12.dp.toPx() / 2 - w / 2, y), Size(w, h), CornerRadius(w / 2))
}

@Composable
private fun SuggestionStrip(words: List<String>, onPick: (String) -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(48.dp).padding(start = 8.dp).testTag(ImportTags.STRIP),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        words.forEachIndexed { i, w ->
            Box(
                Modifier.fillMaxHeight().clickable(role = Role.Button) { onPick(w) },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.height(40.dp).clip(RoundedCornerShape(Shapes.input)).background(colors.accentSoft).padding(horizontal = 16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Txt(if (PhraseMask.active) PhraseMask.bullets(w) else w, T.ui, colors.accentText, Modifier.testTag(PhraseTags.suggestion(i)))
                }
            }
        }
    }
}
