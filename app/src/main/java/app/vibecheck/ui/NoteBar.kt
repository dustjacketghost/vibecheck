package app.vibecheck.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * The short notes at the bottom of the screen, such as the one with Undo. They look like Home's
 * update bar: a rounded card with the accent's fade around it, and a filled button.
 */
@Composable
internal fun NoteHost(state: SnackbarHostState, modifier: Modifier = Modifier) {
    SnackbarHost(state, modifier) { note ->
        val colors = MaterialTheme.colorScheme
        val shape = RoundedCornerShape(24.dp)
        val action = note.visuals.actionLabel
        Row(
            Modifier
                .padding(12.dp)
                .fillMaxWidth()
                .clip(shape)
                .background(colors.surfaceContainerHigh)
                .border(1.5.dp, LocalAccent.current.gradient, shape)
                .heightIn(min = 60.dp)
                .padding(start = 20.dp, top = 6.dp, end = if (action != null) 10.dp else 20.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                note.visuals.message,
                style = MaterialTheme.typography.titleSmall,
                color = colors.onSurface,
                modifier = Modifier.weight(1f).padding(vertical = 6.dp),
            )
            if (action != null) FadeButton(action) { note.performAction() }
        }
    }
}

/** A small button filled with the accent's fade, for the bars and cards that ask for one tap. */
@Composable
internal fun FadeButton(label: String, onClick: () -> Unit) {
    val accent = LocalAccent.current
    Box(
        Modifier
            .heightIn(min = 48.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.heightIn(min = 40.dp).clip(CircleShape).background(accent.gradient).padding(horizontal = 20.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = accent.onGradient)
        }
    }
}
