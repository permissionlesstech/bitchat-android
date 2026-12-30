package com.bitchat.android.core.ui

import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import com.bitchat.android.core.ui.component.sheet.pageTop
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import com.bitchat.android.core.ui.component.sheet.LocalPresentation
import com.bitchat.android.core.ui.component.sheet.Presentation

/**
 * The widest a column of content gets. On a tablet a full-width row puts its label and its
 * control a screen apart, so content stops here and sits centred on the paper.
 */
val ContentMaxWidth = 600.dp

/**
 * Lays the content out at most [ContentMaxWidth] wide, centred in the space this element takes.
 * Put it after modifiers that should still span the whole width, such as a background.
 */
fun Modifier.readableContentWidth(): Modifier = this
    .fillMaxWidth()
    .wrapContentWidth(Alignment.CenterHorizontally)
    .widthIn(max = ContentMaxWidth)

/**
 * Full-screen edge-to-edge container for Navigation 3 destinations that were previously
 * hosted in stacked modal bottom sheets. Headers inside it show a back arrow rather than the
 * sheet's close button (see [LocalPresentation]).
 */
@Composable
fun BitchatScreenContainer(
    modifier: Modifier = Modifier,
    applySystemBarInsets: Boolean = true,
    /**
     * Lets a list run on behind the navigation bar instead of being cut off above it. The content
     * adds the bar's height to its own bottom padding.
     */
    extendsBehindNavigationBar: Boolean = false,
    content: @Composable BoxScope.() -> Unit
) {
    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(
                    if (applySystemBarInsets) {
                        Modifier
                            .windowInsetsPadding(WindowInsets.pageTop)
                            .then(
                                if (extendsBehindNavigationBar) Modifier
                                else Modifier.windowInsetsPadding(WindowInsets.navigationBars)
                            )
                    } else {
                        Modifier
                    }
                )
                .readableContentWidth(),
        ) {
            CompositionLocalProvider(LocalPresentation provides Presentation.Page) {
                content()
            }
        }
    }
}
