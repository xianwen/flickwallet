package app.flickwallet.screens

import app.flickwallet.R
import app.flickwallet.model.AppText
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import app.flickwallet.model.ActivityItems
import app.flickwallet.ui.Icon
import app.flickwallet.ui.Icons
import app.flickwallet.ui.LocalCardPad
import app.flickwallet.ui.LocalInCard
import app.flickwallet.ui.Shapes
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.colors

object HiddenTags {
    const val LINE = "hidden-line"
}

@Composable
fun HiddenLine(count: Int, expanded: Boolean, onToggle: () -> Unit) {
    val c = colors
    val state = AppText(if (expanded) R.string.state_expanded else R.string.state_collapsed)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).testTag(HiddenTags.LINE)
            .clickable(role = Role.Button, onClick = onToggle)
            .clearAndSetSemantics {
                contentDescription = ActivityItems.said(count)
                role = Role.Button
                stateDescription = state
                onClick { onToggle(); true }
                if (expanded) collapse { onToggle(); true } else expand { onToggle(); true }
            }
            .padding(horizontal = if (LocalInCard.current) LocalCardPad.current else Shapes.gutter, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(c.ink.copy(alpha = 0.05f)), contentAlignment = Alignment.Center) {
            Icon(Icons.EyeOff, c.ink2, 20.dp)
        }
        Spacer(Modifier.width(12.dp))
        Txt(ActivityItems.label(count), T.body, c.ink2, Modifier.weight(1f))
        Icon(if (expanded) Icons.ChevronUp else Icons.ChevronDown, c.ink2, 18.dp)
    }
}
