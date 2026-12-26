package app.flickwallet.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.role
import androidx.compose.ui.unit.dp
import app.flickwallet.ui.Icon
import app.flickwallet.ui.Icons
import app.flickwallet.ui.colors

internal val VISIBILITY_TARGET = 48.dp

@Composable
internal fun VisibilityButton(
    glyph: AssetState.Glyph,
    fixed: Boolean,
    role: Role,
    modifier: Modifier = Modifier,
    said: SemanticsPropertyReceiver.() -> Unit,
    onClick: () -> Unit,
) {
    Box(
        modifier.size(VISIBILITY_TARGET).clip(RoundedCornerShape(12.dp))
            .clickable(role = role, onClick = onClick)
            .clearAndSetSemantics {
                this.role = role
                said()
            },
        contentAlignment = Alignment.Center,
    ) { VisibilityGlyph(glyph, fixed) }
}

@Composable
internal fun VisibilityGlyph(glyph: AssetState.Glyph, fixed: Boolean) = Icon(glyph.vector(), if (fixed) colors.ink else colors.ink2, 24.dp)

private fun AssetState.Glyph.vector(): ImageVector = when (this) {
    AssetState.Glyph.EYE -> Icons.Eye
    AssetState.Glyph.EYE_OFF -> Icons.EyeOff
    AssetState.Glyph.PIN -> Icons.Pin
}
