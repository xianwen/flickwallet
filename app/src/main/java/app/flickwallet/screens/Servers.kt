package app.flickwallet.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import app.flickwallet.model.AppModel
import app.flickwallet.model.ServerList
import app.flickwallet.nav.Nav
import app.flickwallet.nav.Route
import app.flickwallet.ui.Card
import app.flickwallet.ui.FlickTextField
import app.flickwallet.ui.Gap
import app.flickwallet.ui.Icon
import app.flickwallet.ui.Icons
import app.flickwallet.ui.Screen
import app.flickwallet.ui.Section
import app.flickwallet.ui.Shapes
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.colors
import app.flickwallet.ui.fieldBox

import app.flickwallet.core.ChainKind
import app.flickwallet.ui.Pill
@Composable
fun ServersScreen(nav: Nav, model: AppModel) {
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (true) {
                launch { model.probeBtcServers() }
                launch { model.probeTronServers() }
                launch { model.probeEthServers() }
                launch { model.probePriceSources() }
                delay(30_000)
            }
        }
    }
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(2_000)
            tick++
        }
    }
    model.online.collectAsStateWithLifecycle().value
    model.ownBtc.collectAsStateWithLifecycle().value
    model.ownBtcCertChanged.collectAsStateWithLifecycle().value
    model.btcServers.changes.collectAsStateWithLifecycle().value
    @Suppress("UNUSED_EXPRESSION") tick
    val v = ServerList.view(model.serverListInput())
    Screen(pane = "Servers", title = "Servers", onBack = { nav.back() }) {
        v.top?.let { Section { Txt(it, T.uiRegular, colors.ink2, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) } }
        v.groups.forEach { g -> ServerGroup(g, nav) }
        Section {
            Gap(20.dp)
            Txt(v.privacy, T.uiRegular, colors.ink2)
        }
        Gap(24.dp)
    }
}

@Composable
private fun ServerGroup(g: ServerList.Group, nav: Nav) {
    Column(Modifier.fillMaxWidth().padding(start = Shapes.gutter, end = Shapes.gutter, top = 20.dp, bottom = 8.dp)) {
        Txt(g.label, T.group, colors.ink2, Modifier.semantics { heading() })
        g.sentence?.let { Txt(it, T.uiRegular, colors.ink2, Modifier.padding(top = 2.dp).semantics { liveRegion = LiveRegionMode.Polite }) }
    }
    Card {
        g.rows.forEach { r -> ServerRow(r, nav) }
    }
}

@Composable
internal fun ServerRow(r: ServerList.Row, nav: Nav) {
    val open: (() -> Unit)? = r.own?.let { c -> { nav.push(if (c == ChainKind.BTC) Route.OwnBtcServer else Route.OwnEndpoint(c)) } }
    val label = r.own?.let { "Edit your ${ServerList.label(it)} server" }
    val spoken = listOfNotNull(r.host, r.pill?.word, r.second).joinToString(", ")
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .then(if (open != null) Modifier.clickable(role = Role.Button, onClickLabel = label, onClick = open) else Modifier)
            .semantics(mergeDescendants = true) { contentDescription = spoken }
            .padding(horizontal = Shapes.cardPad, vertical = 12.dp)
            .then(if (r.dimmed) Modifier.alpha(0.5f) else Modifier),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val second: @Composable () -> Unit = {
            r.second?.let {
                if (it == ServerList.YOUR_SERVER_PLAIN) Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Alert, colors.warn, 18.dp)
                    Spacer(Modifier.width(6.dp))
                    Txt(it, T.uiRegular, colors.ink)
                } else Txt(it, T.uiRegular, colors.ink2)
            }
        }
        val pill = r.pill
        if (pill != null && open == null) {
            HostAndPill(r.host, pill, second, Modifier.weight(1f))
        } else {
            Column(Modifier.weight(1f)) {
                Txt(breakableHost(r.host), T.body, colors.ink)
                second()
            }
            pill?.let { p ->
                Spacer(Modifier.width(12.dp))
                StatusPill(p)
            }
        }
        if (open != null) {
            Spacer(Modifier.width(8.dp))
            Icon(Icons.Chevron, colors.ink2, 20.dp)
        }
    }
}

@Composable
private fun HostAndPill(host: String, pill: ServerList.RowPill, second: @Composable () -> Unit, modifier: Modifier) {
    val gap = with(androidx.compose.ui.platform.LocalDensity.current) { 12.dp.roundToPx() }
    val under = with(androidx.compose.ui.platform.LocalDensity.current) { 6.dp.roundToPx() }
    androidx.compose.ui.layout.Layout(
        content = {
            Txt(breakableHost(host), T.body, colors.ink)
            StatusPill(pill)
            Column { second() }
        },
        modifier = modifier,
    ) { ms, c ->
        val (h, p, s) = ms
        val loose = c.copy(minWidth = 0, minHeight = 0)
        val pp = p.measure(loose)
        val beside = h.maxIntrinsicWidth(androidx.compose.ui.unit.Constraints.Infinity) + gap + pp.width <= c.maxWidth
        if (beside) {
            val textW = (c.maxWidth - gap - pp.width).coerceAtLeast(0)
            val hp = h.measure(loose.copy(maxWidth = textW))
            val sp = s.measure(loose.copy(maxWidth = textW))
            val textH = hp.height + sp.height
            val height = maxOf(textH, pp.height)
            layout(c.maxWidth, height) {
                hp.place(0, (height - textH) / 2)
                sp.place(0, (height - textH) / 2 + hp.height)
                pp.place(c.maxWidth - pp.width, (height - pp.height) / 2)
            }
        } else {
            val hp = h.measure(loose)
            val sp = s.measure(loose)
            layout(c.maxWidth, hp.height + under + pp.height + sp.height) {
                hp.place(0, 0)
                pp.place(0, hp.height + under)
                sp.place(0, hp.height + under + pp.height)
            }
        }
    }
}

@Composable
internal fun StatusPill(p: ServerList.RowPill) {
    val (bg, fg) = when (p) {
        ServerList.RowPill.DOWN, ServerList.RowPill.BLOCKED, ServerList.RowPill.STOPPED -> colors.dangerSoft to colors.danger
        ServerList.RowPill.SLOW, ServerList.RowPill.RATE_LIMITED -> colors.warnSoft to colors.warn
    }
    Pill(p.word, bg, fg)
}

internal fun breakableHost(host: String): String {
    val dots = host.replace(".", ".​")
    return if (host.length > 32) dots else dots.replace("-", "‑")
}

@Composable
internal fun ServerField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    error: Boolean = false,
    number: Boolean = false,
    placeholder: String? = null,
    enabled: Boolean = true,
) {
    var focused by remember { mutableStateOf(false) }
    Column(modifier) {
        Txt(label, T.uiRegular, colors.ink2)
        Gap(8.dp)
        Box(Modifier.fillMaxWidth().heightIn(min = 56.dp).fieldBox(focused, error, colors).padding(16.dp)) {
            if (value.isEmpty() && placeholder != null) Txt(placeholder, T.body, colors.ink3)
            FlickTextField(
                value, onChange,
                Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }.semantics {
                    contentDescription = label
                    if (error) error("Check $label")
                },
                enabled = enabled,
                textStyle = T.body.copy(color = if (enabled) colors.ink else colors.ink2),
                singleLine = true,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = if (number) KeyboardType.Number else KeyboardType.Uri),
            )
        }
    }
}

@Composable
internal fun ResultLine(text: String, danger: Boolean, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(top = 12.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
        if (danger) {
            Icon(Icons.Alert, colors.danger, 20.dp, Modifier.padding(top = 1.dp))
            Spacer(Modifier.width(8.dp))
        }
        Txt(text, T.uiRegular, if (danger) colors.danger else colors.ink2)
    }
}
