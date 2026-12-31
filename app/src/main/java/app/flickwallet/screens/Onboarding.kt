package app.flickwallet.screens

import app.flickwallet.nav.openImport
import app.flickwallet.nav.openCheckPhrase
import app.flickwallet.screens.secret.SecretProbe
import androidx.compose.ui.res.stringResource
import app.flickwallet.model.AppText
import android.app.Activity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import app.flickwallet.R
import app.flickwallet.model.AppModel
import app.flickwallet.model.DebugEndpoints
import app.flickwallet.model.PhraseCheck
import app.flickwallet.model.PhraseMask
import app.flickwallet.nav.Nav
import app.flickwallet.nav.Route
import app.flickwallet.ui.Gap
import app.flickwallet.ui.Heading
import app.flickwallet.ui.PrimaryButton
import app.flickwallet.ui.Screen
import app.flickwallet.ui.SecondaryButton
import app.flickwallet.ui.Section
import app.flickwallet.ui.Shapes
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.colors

val WELCOME_LINE: String get() = AppText(R.string.welcome_chains)

@Composable
fun WelcomeScreen(nav: Nav, model: AppModel, activity: Activity) {
    LaunchedEffect(Unit) { model.dropPendingPin() }
    val scope = rememberCoroutineScope()
    fun skipPin() = DebugEndpoints.noAuthVault
    var creating by remember { mutableStateOf(false) }
    Screen(
        pane = stringResource(R.string.welcome_pane),
        gradient = true,
        scroll = false,
        bottom = {
            PrimaryButton(stringResource(R.string.welcome_create), {
                if (!skipPin()) {
                    nav.push(Route.SetPin(Route.SetPinPurpose.CREATE))
                } else if (!creating) {
                    creating = true
                    scope.launch {
                        try {
                            if (model.createNow(activity) == AppModel.SaveResult.Ok) nav.reset(Route.Home)
                        } finally {
                            creating = false
                        }
                    }
                }
            }, Modifier.fillMaxWidth())
            Gap(12.dp)
            SecondaryButton(stringResource(R.string.welcome_import_existing), { if (skipPin()) nav.openImport() else nav.push(Route.SetPin(Route.SetPinPurpose.IMPORT)) }, Modifier.fillMaxWidth())
        },
    ) {
        Spacer(Modifier.weight(1f))
        Section {
            Image(painterResource(R.drawable.ic_mark), contentDescription = null, modifier = Modifier.height(44.dp))
            Gap(12.dp)
            Heading(stringResource(R.string.app_name), T.input)
            Gap(8.dp)
            Txt(stringResource(R.string.welcome_chains), T.body, colors.ink2)
            Gap(16.dp)
        }
    }
}

@Composable
fun WordGrid(words: List<String>) {
    SecretProbe.Live(words.isNotEmpty())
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
fun BackupScreen(nav: Nav, model: AppModel, end: Route.BackupEnd) {
    val words = nav.secrets?.words.orEmpty()
    if (words.isEmpty()) {
        LaunchedEffect(Unit) { nav.popTo { it == Route.Home } }
        return
    }
    Screen(
        pane = stringResource(R.string.recovery_phrase),
        onBack = {
            model.dropBackup()
            nav.back()
        },
        bottom = { PrimaryButton(stringResource(R.string.backup_wrote_it_down), { nav.openCheckPhrase(end) }, Modifier.fillMaxWidth()) },
    ) {
        Section {
            Heading(stringResource(R.string.recovery_phrase))
            Gap(12.dp)
            Txt(stringResource(R.string.backup_never_share), T.body, colors.ink2)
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
    fun suggestion(i: Int) = "${PREFIX}sugg:$i"

    const val WRONG = "check-wrong"
}

@Composable
fun CheckPhraseScreen(nav: Nav, model: AppModel, end: Route.BackupEnd) {
    val words = nav.secrets?.words.orEmpty()
    if (words.isEmpty()) {
        LaunchedEffect(Unit) { nav.popTo { it == Route.Home } }
        return
    }
    SecretProbe.Live(words.isNotEmpty())
    val shown = PhraseMask.words(words)
    val positions = remember { PhraseCheck.positions(words.size) }
    var step by remember { mutableIntStateOf(0) }
    val asked = positions[step]
    val choices = remember(step) { PhraseCheck.choices(words, asked) }
    var wrong by remember(step) { mutableStateOf<Int?>(null) }
    var done by remember { mutableStateOf(false) }

    fun tap(idx: Int) {
        if (done) return
        wrong = null
        if (!PhraseCheck.accepts(words, asked, idx)) {
            wrong = idx
            return
        }
        if (step < positions.lastIndex) {
            step++
            return
        }
        done = true
        nav.popTo { it == Route.Home }
        if (end == Route.BackupEnd.RECEIVE) nav.push(Route.Receive)
        model.finishBackupAfterLeaving()
    }

    val wordN = stringResource(R.string.check_word, asked + 1)
    Screen(pane = wordN, onBack = { nav.back() }, scroll = false) {
        Spacer(Modifier.weight(1f))
        Column(Modifier.fillMaxWidth().padding(horizontal = Shapes.gutter), horizontalAlignment = Alignment.CenterHorizontally) {
            StepDots(step + 1, PhraseCheck.STEPS)
            Gap(16.dp)
            Heading(wordN, T.screen.copy(textAlign = TextAlign.Center))
            Gap(12.dp)
            Box(
                Modifier.fillMaxWidth().heightIn(min = 22.dp).testTag(PhraseTags.WRONG).semantics { liveRegion = LiveRegionMode.Assertive },
                contentAlignment = Alignment.Center,
            ) {
                if (wrong != null) Txt(stringResource(R.string.check_wrong_word), T.uiRegular.copy(textAlign = TextAlign.Center), colors.danger)
            }
            Gap(18.dp)
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                choices.chunked(2).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        row.forEach { idx ->
                            val bad = wrong == idx
                            Box(
                                Modifier.weight(1f).heightIn(min = 60.dp).clip(RoundedCornerShape(12.dp))
                                    .background(if (bad) colors.dangerSoft else colors.mutedBg)
                                    .testTag(PhraseTags.chip(idx))
                                    .clickable(role = Role.Button) { tap(idx) }
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Txt(
                                    shown[idx],
                                    T.titleRegular.copy(textAlign = TextAlign.Center),
                                    if (bad) colors.danger else colors.ink,
                                    Modifier.testTag(PhraseTags.chipWord(idx)),
                                )
                            }
                        }
                        if (row.size < 2) Spacer(Modifier.weight(1f))
                    }
                }
            }
            Gap(32.dp)
        }
        Spacer(Modifier.fillMaxWidth().navigationBarsPadding())
    }
}

@Composable
internal fun phraseMaskTransformation(): androidx.compose.ui.text.input.VisualTransformation =
    if (!PhraseMask.active) androidx.compose.ui.text.input.VisualTransformation.None else MaskAll

internal object MaskAll : androidx.compose.ui.text.input.VisualTransformation {
    override fun filter(text: androidx.compose.ui.text.AnnotatedString) = androidx.compose.ui.text.input.TransformedText(
        androidx.compose.ui.text.AnnotatedString(PhraseMask.bullets(text.text)),
        androidx.compose.ui.text.input.OffsetMapping.Identity,
    )
}
