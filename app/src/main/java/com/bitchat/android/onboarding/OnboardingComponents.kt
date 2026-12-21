package com.bitchat.android.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.bitchat.android.ui.theme.BitchatFontFamily

/**
 * A button in the fixed action area of an onboarding screen.
 */
internal data class OnboardingButton(val label: String, val onClick: () -> Unit)

/**
 * Shared onboarding layout: scrollable content above actions pinned to the bottom, so the primary
 * button keeps the same position on every step and stays reachable on small screens and with
 * large text.
 */
@Composable
internal fun OnboardingScaffold(
    modifier: Modifier,
    primary: OnboardingButton?,
    secondary: OnboardingButton? = null,
    isLoading: Boolean = false,
    contentAlignment: Alignment = Alignment.TopStart,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(modifier = modifier.padding(24.dp)) {
        // Padding outside the scroll keeps clipped text off the buttons.
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(bottom = 16.dp),
            contentAlignment = contentAlignment
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                content = content
            )
        }

        if (secondary != null) {
            TextButton(
                onClick = secondary.onClick,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 4.dp),
                enabled = !isLoading
            ) {
                Text(
                    text = secondary.label,
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = BitchatFontFamily,
                    textAlign = TextAlign.Center
                )
            }
        }
        if (primary != null) {
            Button(
                onClick = primary.onClick,
                modifier = Modifier.fillMaxWidth(),
                enabled = !isLoading
            ) {
                if (isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                }
                Text(
                    text = primary.label,
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = BitchatFontFamily,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

/**
 * Onboarding step asking for a single thing: icon, title, and a short explanation.
 */
@Composable
internal fun OnboardingPrompt(
    modifier: Modifier,
    icon: ImageVector,
    title: String,
    body: String? = null,
    primary: OnboardingButton? = null,
    secondary: OnboardingButton? = null,
    isLoading: Boolean = false,
    accent: Color = MaterialTheme.colorScheme.primary
) {
    OnboardingScaffold(
        modifier = modifier,
        primary = primary,
        secondary = secondary,
        isLoading = isLoading,
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(64.dp),
                tint = accent
            )
            Spacer(modifier = Modifier.height(24.dp))
            Text(
                text = title,
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.headlineSmall,
                fontFamily = BitchatFontFamily,
                fontWeight = FontWeight.Bold,
                color = accent,
                textAlign = TextAlign.Center
            )
            if (body != null) {
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = body,
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = BitchatFontFamily,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.8f),
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}
