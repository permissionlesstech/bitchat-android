package com.bitchat.android.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Power
import androidx.compose.material.icons.filled.Wifi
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.R
import com.bitchat.android.ui.theme.BitchatFontFamily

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
    val colorScheme = MaterialTheme.colorScheme

    OnboardingScaffold(
        modifier = modifier,
        primary = OnboardingButton(stringResource(R.string.grant_permissions), onContinue),
        isLoading = isRequesting
    ) {
        Text(
            text = stringResource(R.string.app_name),
            modifier = Modifier.semantics { heading() },
            style = MaterialTheme.typography.headlineLarge,
            fontFamily = BitchatFontFamily,
            fontWeight = FontWeight.Bold,
            fontSize = 32.sp,
            color = colorScheme.onBackground
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.onboarding_privacy),
            style = MaterialTheme.typography.bodySmall,
            fontFamily = BitchatFontFamily,
            color = colorScheme.onBackground.copy(alpha = 0.8f)
        )
        Spacer(modifier = Modifier.height(20.dp))
        permissionCategories.forEach { category ->
            PermissionRow(category)
        }
    }
}

@Composable
private fun PermissionRow(category: PermissionCategory) {
    val colorScheme = MaterialTheme.colorScheme

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
            .padding(vertical = 12.dp)
    ) {
        Icon(
            imageVector = category.type.icon,
            contentDescription = null,
            tint = colorScheme.primary,
            modifier = Modifier.size(24.dp)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(category.type.title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Medium,
                color = colorScheme.onBackground
            )
            Text(
                text = stringResource(category.type.description),
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onBackground.copy(alpha = 0.8f)
            )
        }
        // Space is always reserved so text does not reflow once a permission is granted.
        Box(modifier = Modifier.size(24.dp)) {
            if (category.isGranted) {
                Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = stringResource(R.string.perm_granted),
                    tint = colorScheme.primary
                )
            }
        }
    }
}

private val PermissionType.icon: ImageVector
    get() = when (this) {
        PermissionType.NEARBY_DEVICES -> Icons.Filled.Bluetooth
        PermissionType.PRECISE_LOCATION,
        PermissionType.BACKGROUND_LOCATION -> Icons.Filled.LocationOn
        PermissionType.NOTIFICATIONS -> Icons.Filled.Notifications
        PermissionType.WIFI_AWARE -> Icons.Filled.Wifi
        PermissionType.BACKGROUND_ACTIVITY -> Icons.Filled.Power
    }
