package com.bitchat.android.ui.crew

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperReveal

/**
 * Lets this crew find us through the phones around us and, once that is of use to someone, asks to
 * do the same for others.
 */
@Composable
internal fun CrewFindControls(state: CrewRadarState, actions: CrewRadarActions) {
    CrewSwitchRow(
        title = stringResource(R.string.crew_findable_title),
        subtitle = stringResource(R.string.crew_findable_note),
        isOn = state.isFindable,
        onChange = actions.onFindableChange
    )
    PaperReveal(visible = state.isFindable || state.helpsFind) {
        Column {
            PaperDivider()
            CrewSwitchRow(
                title = stringResource(R.string.crew_help_find_title),
                subtitle = stringResource(R.string.crew_help_find_note),
                isOn = state.helpsFind,
                onChange = actions.onHelpsFindChange
            )
            CrewRevealedBlocker(state.helpBlocker, actions.onResolvePositionBlocker)
        }
    }
}
