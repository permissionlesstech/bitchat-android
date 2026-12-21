package com.bitchat.android.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperRowIconGap
import com.bitchat.android.core.ui.component.paper.PaperRowIconInset
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType

/**
 * Lists what bitchat needs, why, and what is already granted, before requesting permissions.
 */
@Composable
fun PermissionExplanationScreen(
    modifier: Modifier,
    permissionCategories: List<PermissionCategory>,
    onContinue: () -> Unit,
    isRequesting: Boolean = false
) {
    val palette = LocalPaperPalette.current

    OnboardingScaffold(
        modifier = modifier,
        primary = OnboardingButton(stringResource(R.string.grant_permissions), onContinue),
        isLoading = isRequesting
    ) {
        Column(
            modifier = Modifier.padding(horizontal = OnboardingCopyInset),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.app_name),
                style = PaperType.display,
                color = palette.ink,
                modifier = Modifier.semantics { heading() }
            )
            Text(
                text = stringResource(R.string.onboarding_privacy),
                style = MaterialTheme.typography.bodyLarge,
                color = palette.inkMuted
            )
        }
        Spacer(modifier = Modifier.height(28.dp))
        PaperCard(modifier = Modifier.fillMaxWidth()) {
            permissionCategories.forEachIndexed { index, category ->
                if (index > 0) PaperDivider(startInset = PaperRowIconInset)
                PermissionRow(category)
            }
        }
    }
}

@Composable
private fun PermissionRow(category: PermissionCategory) {
    val palette = LocalPaperPalette.current

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(PaperRowIconGap),
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
            .heightIn(min = 64.dp)
            .padding(horizontal = PaperSpacing.Card, vertical = 12.dp)
    ) {
        PaperRowIcon(icon = category.type.icon)
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = stringResource(category.type.title),
                style = MaterialTheme.typography.bodyLarge,
                color = palette.ink
            )
            Text(
                text = stringResource(category.type.description),
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkMuted
            )
        }
        // Space is always reserved so text does not reflow once a permission is granted.
        Box(modifier = Modifier.size(20.dp)) {
            if (category.isGranted) {
                Icon(
                    imageVector = PaperIcons.CircleCheck,
                    contentDescription = stringResource(R.string.perm_granted),
                    tint = palette.accentGreen,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

private val PermissionType.icon: ImageVector
    get() = when (this) {
        PermissionType.NEARBY_DEVICES -> PaperIcons.Bluetooth
        PermissionType.PRECISE_LOCATION,
        PermissionType.BACKGROUND_LOCATION -> PaperIcons.MapPin
        PermissionType.NOTIFICATIONS -> PaperIcons.Bell
        PermissionType.WIFI_AWARE -> PaperIcons.Wifi
        PermissionType.BACKGROUND_ACTIVITY -> PaperIcons.Power
    }
