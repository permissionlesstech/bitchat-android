package com.bitchat.android.ui.crew

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.groups.crew.CrewMemberPin
import com.bitchat.android.groups.crew.CrewRelativeVector
import com.bitchat.android.ui.people.PeerAvatar
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.colorForPeer
import com.bitchat.android.model.PeerIdentity

/** Something under way or wrong, in [tint]: an outlined wash rather than a white card. */
@Composable
internal fun Modifier.crewTintedCard(tint: Color): Modifier {
    val isDark = LocalPaperPalette.current.isDark
    return this
        .fillMaxWidth()
        .clip(PaperShapes.Card)
        .background(tint.copy(alpha = if (isDark) 0.14f else 0.08f))
        .border(1.dp, tint.copy(alpha = if (isDark) 0.40f else 0.28f), PaperShapes.Card)
}

@Composable
internal fun CrewNoteText(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier,
        style = MaterialTheme.typography.bodySmall,
        color = LocalPaperPalette.current.inkFaint
    )
}

/** The colour of a member everywhere in the app; ours is the self accent. */
@Composable
internal fun crewMemberColor(pin: CrewMemberPin, isSelf: Boolean): Color {
    val palette = LocalPaperPalette.current
    return if (isSelf) palette.accentOrange else colorForPeer(PeerIdentity.fingerprint(pin.fingerprint), palette)
}

@Composable
internal fun CrewMemberAvatar(pin: CrewMemberPin) {
    PeerAvatar(name = pin.nickname, color = crewMemberColor(pin, isSelf = false))
}

/** Points toward [vector], turned with the phone when [heading] is known. */
@Composable
internal fun CrewBearingArrow(vector: CrewRelativeVector, tint: Color, size: Dp, heading: () -> Float?) {
    Icon(
        Icons.Filled.Navigation,
        contentDescription = null,
        tint = tint,
        modifier = Modifier
            .size(size)
            .graphicsLayer { rotationZ = CrewHeading.onScreen(vector.bearingDegrees, heading()) }
    )
}
