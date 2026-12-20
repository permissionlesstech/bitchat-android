package com.bitchat.android.onboarding

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.polished.GroupedDivider
import com.bitchat.android.core.ui.component.polished.GroupedRow
import com.bitchat.android.core.ui.component.polished.GroupedRowDividerInsetWithIcon
import com.bitchat.android.core.ui.component.polished.GroupedSection
import com.bitchat.android.core.ui.component.polished.IconTile
import com.bitchat.android.core.ui.component.polished.BitchatPrimaryButton
import com.bitchat.android.ui.theme.LocalBitchatPalette

/**
 * Welcome screen shown before requesting permissions: the bitchat mark, what each permission
 * is for, and the privacy promise, with a single sticky call to action.
 */
@Composable
fun PermissionExplanationScreen(
    modifier: Modifier,
    permissionCategories: List<PermissionCategory>,
    onContinue: () -> Unit
) {
    OnboardingLayout(
        modifier = modifier,
        actions = {
            BitchatPrimaryButton(
                text = stringResource(R.string.grant_permissions),
                onClick = onContinue,
                modifier = Modifier.fillMaxWidth(),
            )
        },
    ) {
        Spacer(Modifier.height(16.dp))
        OnboardingAppMark()
        Spacer(Modifier.height(20.dp))
        OnboardingTitleBlock(
            title = stringResource(R.string.app_name),
            body = stringResource(R.string.about_tagline),
            titleStyle = MaterialTheme.typography.headlineLarge,
        )
        Spacer(Modifier.height(32.dp))

        if (permissionCategories.isNotEmpty()) {
            GroupedSection(title = stringResource(R.string.permissions_header)) {
                permissionCategories.forEachIndexed { index, category ->
                    if (index > 0) GroupedDivider(startInset = GroupedRowDividerInsetWithIcon)
                    PermissionRow(category)
                }
            }
            Spacer(Modifier.height(24.dp))
        }

        OnboardingPromiseCard(
            icon = Icons.Rounded.Shield,
            title = stringResource(R.string.privacy_protected),
            bullets = stringResource(R.string.privacy_bullets),
        )
    }
}

@Composable
private fun PermissionRow(category: PermissionCategory) {
    val tileColor = permissionTileColor(category.type)
    GroupedRow(
        title = category.type.nameValue,
        subtitle = category.description,
        leading = {
            IconTile(
                icon = permissionIcon(category.type),
                color = tileColor,
                iconTint = tileGlyphColor(tileColor),
            )
        },
    )
}

@Composable
private fun permissionTileColor(type: PermissionType): Color {
    val colors = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    return when (type) {
        PermissionType.NEARBY_DEVICES -> palette.link
        PermissionType.PRECISE_LOCATION -> colors.primary
        PermissionType.BACKGROUND_LOCATION -> colors.primary
        PermissionType.WIFI_AWARE -> palette.accentPurple
        PermissionType.NOTIFICATIONS -> palette.accentOrange
        PermissionType.MICROPHONE -> palette.accentOrange
        PermissionType.BATTERY_OPTIMIZATION -> colors.primary
        PermissionType.OTHER -> palette.textTertiary
    }
}

private fun permissionIcon(permissionType: PermissionType): ImageVector {
    return when (permissionType) {
        PermissionType.NEARBY_DEVICES -> Icons.Rounded.Bluetooth
        PermissionType.PRECISE_LOCATION -> Icons.Rounded.LocationOn
        PermissionType.BACKGROUND_LOCATION -> Icons.Rounded.MyLocation
        PermissionType.MICROPHONE -> Icons.Rounded.Mic
        PermissionType.NOTIFICATIONS -> Icons.Rounded.Notifications
        PermissionType.WIFI_AWARE -> Icons.Rounded.Wifi
        PermissionType.BATTERY_OPTIMIZATION -> Icons.Rounded.BatteryChargingFull
        PermissionType.OTHER -> Icons.Rounded.Settings
    }
}
