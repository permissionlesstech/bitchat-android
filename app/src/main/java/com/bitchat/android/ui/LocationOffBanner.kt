package com.bitchat.android.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.paperCard
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.ui.placefeed.openLocationSourceSettings
import com.bitchat.android.ui.theme.LocalPaperPalette

/**
 * Shown over the mesh chat while the phone's location is off: Android then finds no new Bluetooth
 * devices, but everything else goes on. Once closed it stays away until location was on again.
 */
@Composable
internal fun LocationOffBanner(isOnMesh: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val isLocationOn by LocationChannelManager.getInstance(context).systemLocationEnabled
        .collectAsStateWithLifecycle()
    var isClosed by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(isLocationOn) { if (isLocationOn) isClosed = false }
    if (!isOnMesh || isLocationOn || isClosed) return
    LocationOffBanner(
        onTurnOn = { openLocationSourceSettings(context) },
        onClose = { isClosed = true },
        modifier = modifier
    )
}

@Composable
internal fun LocationOffBanner(onTurnOn: () -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val palette = LocalPaperPalette.current
    // Beside large text the button would leave it a narrow column.
    val isButtonBelow = LocalDensity.current.fontScale > 1.3f
    val turnOn = @Composable {
        PaperButton(text = stringResource(R.string.location_turn_on), onClick = onTurnOn, compact = true)
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = PaperSpacing.Screen)
            .padding(bottom = 8.dp)
            .paperCard(shape = PaperShapes.CardSmall)
            .padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = if (isButtonBelow) Alignment.Top else Alignment.CenterVertically
    ) {
        Icon(
            imageVector = PaperIcons.MapPinOff,
            contentDescription = null,
            tint = palette.accentOrange,
            modifier = Modifier
                .padding(top = if (isButtonBelow) 6.dp else 0.dp, end = 12.dp)
                .size(20.dp)
        )
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Column(modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
                Text(
                    text = stringResource(R.string.location_off_title),
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.ink
                )
                Text(
                    text = stringResource(R.string.location_off_text),
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkMuted
                )
            }
            if (isButtonBelow) Box(modifier = Modifier.padding(vertical = 8.dp)) { turnOn() }
        }
        if (!isButtonBelow) turnOn()
        PaperIconButton(
            icon = PaperIcons.Close,
            contentDescription = stringResource(R.string.dismiss),
            onClick = onClose,
            size = 36.dp,
            iconSize = 18.dp,
            flat = true,
            tint = palette.inkMuted
        )
    }
}
