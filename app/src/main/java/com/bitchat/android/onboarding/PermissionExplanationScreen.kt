package com.bitchat.android.onboarding

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.ui.theme.LocalPaperPalette

/**
 * Permission explanation screen shown before requesting permissions
 * Explains why bitchat needs each permission and reassures users about privacy
 */
@Composable
fun PermissionExplanationScreen(
    modifier: Modifier,
    permissionCategories: List<PermissionCategory>,
    onContinue: () -> Unit
) {
    val palette = LocalPaperPalette.current

    OnboardingScaffold(
        modifier = modifier,
        actions = {
            OnboardingPrimaryButton(
                text = stringResource(R.string.grant_permissions),
                onClick = onContinue,
            )
        },
    ) {
        OnboardingWordmark()
        Spacer(Modifier.height(40.dp))
        OnboardingHeadline(
            title = stringResource(R.string.app_name),
            body = stringResource(R.string.about_tagline),
        )
        Spacer(Modifier.height(32.dp))

        // Privacy assurance: the first thing people should read.
        OnboardingSectionLabel(
            text = stringResource(R.string.privacy_protected),
            icon = PaperIcons.ShieldCheck,
            iconContentDescription = stringResource(R.string.cd_privacy_protected),
        )
        OnboardingPointsCard(
            points = bulletPoints(
                text = stringResource(R.string.privacy_bullets),
                icons = listOf(PaperIcons.EyeOff, PaperIcons.Bluetooth, PaperIcons.Globe),
                fallback = PaperIcons.ShieldCheck,
            ),
        )

        Spacer(Modifier.height(PaperSpacing.Group))

        // What will be asked for, and why.
        OnboardingSectionLabel(text = stringResource(R.string.permissions_header))
        OnboardingPointsCard(
            points = permissionCategories.map { category ->
                OnboardingPoint(
                    text = category.type.nameValue,
                    subtitle = category.description,
                    icon = getPermissionIcon(category.type),
                    iconContentDescription = category.type.nameValue,
                    trailing = if (category.isGranted) {
                        {
                            Icon(
                                imageVector = PaperIcons.CircleCheck,
                                contentDescription = null,
                                tint = palette.accentGreen,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    } else {
                        null
                    },
                )
            },
        )
    }
}

private fun getPermissionIcon(permissionType: PermissionType): ImageVector {
    return when (permissionType) {
        PermissionType.NEARBY_DEVICES -> PaperIcons.Bluetooth
        PermissionType.PRECISE_LOCATION -> PaperIcons.MapPin
        PermissionType.BACKGROUND_LOCATION -> PaperIcons.MapPin
        PermissionType.MICROPHONE -> PaperIcons.Mic
        PermissionType.NOTIFICATIONS -> PaperIcons.Bell
        PermissionType.WIFI_AWARE -> PaperIcons.Wifi
        PermissionType.BATTERY_OPTIMIZATION -> PaperIcons.Battery
        PermissionType.OTHER -> PaperIcons.Settings
    }
}
