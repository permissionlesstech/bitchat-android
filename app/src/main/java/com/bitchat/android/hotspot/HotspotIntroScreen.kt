package com.bitchat.android.hotspot

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperCallout
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperGroup
import com.bitchat.android.core.ui.component.paper.PaperHeroIcon
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRowIconInset
import com.bitchat.android.core.ui.component.paper.PaperRowIconSlot
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.onboarding.rememberPermissionRequester
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType

/** One numbered step: a muted mono number, the instruction in sans. */
@Composable
private fun StepRow(number: Int, text: String) {
    val palette = LocalPaperPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .padding(horizontal = PaperSpacing.Card, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Box(
            modifier = Modifier.width(PaperRowIconSlot),
            contentAlignment = Alignment.Center
        ) {
            Text(text = number.toString(), style = PaperType.monoValue, color = palette.inkMuted)
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = palette.ink,
            modifier = Modifier.weight(1f)
        )
    }
}

/** A list of [StepRow]s in one card, separated by inset hairlines. */
@Composable
internal fun StepsGroup(title: String, steps: List<String>) {
    PaperGroup(title = title) {
        steps.forEachIndexed { index, step ->
            if (index > 0) PaperDivider(startInset = PaperRowIconInset)
            StepRow(number = index + 1, text = step)
        }
    }
}

@Composable
fun IntroScreen(onStartHotspot: () -> Unit) {
    val palette = LocalPaperPalette.current
    val requiredPermissions = remember { HotspotPermissions.requiredForSdk() }
    val permission = rememberPermissionRequester(requiredPermissions) { granted ->
        if (granted) onStartHotspot()
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = PaperSpacing.Screen, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(PaperSpacing.Group)
        ) {
            Spacer(modifier = Modifier.height(8.dp))

            PaperHeroIcon(icon = PaperIcons.RadioTower)

            Text(
                text = stringResource(R.string.hotspot_intro_title),
                style = MaterialTheme.typography.headlineMedium,
                color = palette.ink,
                textAlign = TextAlign.Center
            )

            StepsGroup(
                title = stringResource(R.string.hotspot_how_title),
                steps = listOf(
                    stringResource(R.string.hotspot_how_1),
                    stringResource(R.string.hotspot_how_2),
                    stringResource(R.string.hotspot_how_3),
                    stringResource(R.string.hotspot_how_4),
                )
            )

            Column {
                // Permission rationale (if needed)
                PaperReveal(permission.wasDenied && !permission.isBlocked) {
                    HotspotPermissionCallout(Modifier.padding(bottom = PaperSpacing.Group))
                }

                PaperCallout(
                    icon = PaperIcons.CircleAlert,
                    title = stringResource(R.string.hotspot_note_title),
                    body = stringResource(R.string.hotspot_note_body),
                    iconTint = palette.accentOrange
                )
            }
        }

        // Right above the button: it is the answer to the tap on it.
        PaperReveal(permission.isBlocked) {
            HotspotPermissionCallout(
                Modifier
                    .padding(horizontal = PaperSpacing.Screen)
                    .semantics { liveRegion = LiveRegionMode.Polite }
            )
        }

        // The one action, pinned below the scrolling content.
        PaperButton(
            // Starting the hotspot is the user's action. Android will ask for the required
            // permission only when it has not already been granted.
            text = stringResource(
                if (permission.isBlocked) R.string.open_settings else R.string.hotspot_start
            ),
            onClick = {
                // A refusal Android no longer asks about opens settings instead.
                if (permission.isGranted) onStartHotspot() else permission.request()
            },
            leadingIcon = if (permission.isBlocked) null else PaperIcons.Wifi,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = PaperSpacing.Screen, vertical = PaperSpacing.Screen)
                .heightIn(min = 52.dp)
        )
    }
}

/** Why the hotspot needs the permission that is missing. */
@Composable
private fun HotspotPermissionCallout(modifier: Modifier = Modifier) {
    PaperCallout(
        icon = PaperIcons.Info,
        title = stringResource(R.string.hotspot_permission_title),
        iconTint = LocalPaperPalette.current.ink,
        body = stringResource(
            when {
                Build.VERSION.SDK_INT >= HotspotPermissions.ANDROID_17_API_LEVEL ->
                    R.string.hotspot_permission_nearby_and_network
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> R.string.hotspot_permission_nearby
                else -> R.string.hotspot_permission_location
            }
        ),
        modifier = modifier
    )
}
