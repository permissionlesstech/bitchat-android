package com.bitchat.android.ui.chess

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import com.bitchat.android.core.ui.component.paper.PaperAlertDialog
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperDialogAction
import com.bitchat.android.core.ui.component.paper.PaperDropdownMenu
import com.bitchat.android.core.ui.component.paper.PaperMenuAction
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.bitchat.android.chess.ChessAIDifficulty
import com.bitchat.android.chess.ChessColor
import com.bitchat.android.chess.ChessColorPreference
import com.bitchat.android.chess.ChessGameOutcome
import com.bitchat.android.chess.ChessGameState
import com.bitchat.android.chess.ChessMatchSession
import com.bitchat.android.chess.ChessMatchStatus
import com.bitchat.android.chess.ChessMove
import com.bitchat.android.chess.ChessPiece
import com.bitchat.android.chess.ChessPieceType
import com.bitchat.android.chess.ChessRatingCategory
import com.bitchat.android.chess.ChessSessionManager
import com.bitchat.android.chess.ChessSquare
import com.bitchat.android.chess.ChessTerminationReason
import com.bitchat.android.chess.ChessTimeControl
import com.bitchat.android.chess.FideRatingProfile
import com.bitchat.android.R

@Composable
fun ChessDialog(
    peerKey: String,
    opponentName: String,
    localNickname: String,
    manager: ChessSessionManager = ChessSessionManager.shared,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        ChessSheetContent(
            peerKey = peerKey,
            opponentName = opponentName,
            localNickname = localNickname,
            manager = manager,
            onDismiss = onDismiss
        )
    }
}

@Composable
fun ChessSheetContent(
    peerKey: String,
    opponentName: String,
    localNickname: String,
    manager: ChessSessionManager,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    LaunchedEffect(context) {
        manager.attachContext(context)
        manager.peerKeyResolver = com.bitchat.android.services.ContactDirectory::canonicalConversationId
    }
    val matches by manager.matches.collectAsState()
    val ratingProfile by manager.ratingProfile.collectAsState()
    var openMatchId by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(peerKey) {
        if (openMatchId == null) {
            val active = manager.matchesForPeer(peerKey).firstOrNull { it.status == ChessMatchStatus.ACTIVE }
            if (active != null) openMatchId = active.id
        }
    }

    val currentSession = openMatchId?.let { matches[it] }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ChessThemeColors.Background)
    ) {
        if (currentSession != null) {
            ChessMatchScreen(
                session = currentSession,
                localNickname = localNickname,
                ratingProfile = ratingProfile,
                manager = manager,
                onOpenMatch = { openMatchId = it },
                onBackToLobby = { openMatchId = null },
                onBackToChat = onDismiss
            )
        } else {
            ChessLobbyScreen(
                peerKey = peerKey,
                opponentName = opponentName,
                localNickname = localNickname,
                ratingProfile = ratingProfile,
                allMatches = matches.values.sortedByDescending { it.updatedAtMs },
                manager = manager,
                onOpenMatch = { openMatchId = it },
                onDismiss = onDismiss
            )
        }
    }
}

@Composable
private fun ChessLobbyScreen(
    peerKey: String,
    opponentName: String,
    localNickname: String,
    ratingProfile: FideRatingProfile,
    allMatches: List<ChessMatchSession>,
    manager: ChessSessionManager,
    onOpenMatch: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var selectedTimeControl by remember { mutableStateOf(ChessTimeControl.DEFAULT_RAPID) }
    var selectedColorPref by remember { mutableStateOf(ChessColorPreference.RANDOM) }
    var selectedDifficulty by remember { mutableStateOf(ChessAIDifficulty.INTERMEDIATE) }
    var showTimeMenu by remember { mutableStateOf(false) }
    var showColorMenu by remember { mutableStateOf(false) }
    var showDifficultyPicker by remember { mutableStateOf(false) }
    val failedSends by manager.hasFailedSends.collectAsState()

    Column(modifier = Modifier.fillMaxSize()) {
        // Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(ChessThemeColors.PrimaryGreen.copy(alpha = 0.22f)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = localNickname.take(1).uppercase(),
                    color = ChessThemeColors.TextGreen,
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(localNickname, color = ChessThemeColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text(stringResource(R.string.chess_fide_mesh_rating), color = ChessThemeColors.TextSecondary, fontSize = 11.sp)
            }
            val closeLabel = stringResource(R.string.chess_close)
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(ChessThemeColors.Surface)
                    .clickable { onDismiss() },
                contentAlignment = Alignment.Center
            ) {
                Text("✕", color = ChessThemeColors.TextSecondary, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { contentDescription = closeLabel })
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Pending incoming invites
            manager.matchesForPeer(peerKey).filter { it.status == ChessMatchStatus.INCOMING_INVITE }.forEach { invite ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(ChessThemeColors.Surface)
                        .border(1.5.dp, ChessThemeColors.PrimaryGreen.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(
                            stringResource(R.string.chess_challenged_you, invite.opponentName, invite.opponentRating),
                            color = ChessThemeColors.TextPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                        Text(invite.timeControl.localizedLabel(), color = ChessThemeColors.TextGreen, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        PaperButton(
                            text = stringResource(R.string.chess_accept),
                            onClick = { manager.acceptInvite(invite.id); onOpenMatch(invite.id) },
                            modifier = Modifier.weight(1f)
                        )
                        PaperButton(
                            text = stringResource(R.string.chess_decline),
                            onClick = { manager.declineInvite(invite.id) },
                            style = PaperButtonStyle.Secondary,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            // FIDE Rating Strip
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    ChessRatingCategory.BLITZ,
                    ChessRatingCategory.RAPID,
                    ChessRatingCategory.BULLET,
                    ChessRatingCategory.CLASSICAL
                ).forEach { cat ->
                    val stats = ratingProfile.stats(cat)
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(ChessThemeColors.Surface)
                            .padding(vertical = 10.dp, horizontal = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(cat.localizedName(), color = ChessThemeColors.TextSecondary, fontSize = 11.sp)
                        Text(
                            "${stats.rating}${if (stats.isProvisional) "?" else ""}",
                            color = ChessThemeColors.TextPrimary,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 16.sp
                        )
                        Text(stringResource(R.string.chess_record, stats.wins, stats.draws, stats.losses), color = ChessThemeColors.TextSecondary, fontSize = 9.sp)
                    }
                }
            }

            // Time control & color selectors + Big green Play! button
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(modifier = Modifier.weight(1f)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(ChessThemeColors.Surface)
                            .clickable { showTimeMenu = true }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(selectedTimeControl.localizedLabel(), color = ChessThemeColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                        Text("▾", color = ChessThemeColors.TextSecondary)
                    }
                    PaperDropdownMenu(
                        expanded = showTimeMenu,
                        onDismissRequest = { showTimeMenu = false },
                        actions = ChessTimeControl.PRESETS.map { preset ->
                            PaperMenuAction(
                                title = preset.localizedLabel(),
                                isSelected = preset == selectedTimeControl,
                                onClick = { selectedTimeControl = preset }
                            )
                        }
                    )
                }
                Box {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(ChessThemeColors.Surface)
                            .clickable { showColorMenu = true }
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(selectedColorPref.localizedName(), color = ChessThemeColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    }
                    PaperDropdownMenu(
                        expanded = showColorMenu,
                        onDismissRequest = { showColorMenu = false },
                        actions = ChessColorPreference.entries.map { pref ->
                            PaperMenuAction(
                                title = pref.localizedName(),
                                isSelected = pref == selectedColorPref,
                                onClick = { selectedColorPref = pref }
                            )
                        }
                    )
                }
            }

            PaperButton(
                text = stringResource(R.string.chess_play_opponent, opponentName),
                onClick = {
                    val session = manager.sendChallenge(peerKey, opponentName, selectedTimeControl, selectedColorPref)
                    onOpenMatch(session.id)
                },
                modifier = Modifier.fillMaxWidth()
            )

            if (failedSends) {
                Text(
                    stringResource(R.string.message_not_delivered_retry),
                    color = ChessThemeColors.TextGreen,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { manager.retryFailedSends() }
                        .padding(vertical = 4.dp)
                )
            }

            // Active & Recent Games carousel
            val visibleGames = allMatches.filter { it.status != ChessMatchStatus.DECLINED }
            if (visibleGames.isNotEmpty()) {
                Text(stringResource(R.string.chess_active_recent), color = ChessThemeColors.TextSecondary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    visibleGames.forEach { game ->
                        Column(
                            modifier = Modifier
                                .width(166.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(ChessThemeColors.Surface)
                                .clickable { onOpenMatch(game.id) }
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            ChessBoardView(
                                state = game.state,
                                perspective = game.localColor,
                                isInteractive = false,
                                selectedSquare = null,
                                legalTargets = emptySet(),
                                lastMove = game.state.moveHistory.lastOrNull()?.move,
                                onTapSquare = {},
                                modifier = Modifier.size(146.dp)
                            )
                            Text(
                                if (game.isComputerGame) stringResource(R.string.chess_computer, game.aiDifficulty?.localizedLabel() ?: game.opponentName) else game.opponentName,
                                color = ChessThemeColors.TextPrimary,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text("${game.opponentRating} • ${game.timeControl.localizedLabel()}", color = ChessThemeColors.TextSecondary, fontSize = 11.sp)
                        }
                    }
                }
            }

            // Play Computer
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(ChessThemeColors.Surface)
                    .clickable { showDifficultyPicker = !showDifficultyPicker }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(stringResource(R.string.chess_play_computer), color = ChessThemeColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text(selectedDifficulty.localizedLabel(), color = ChessThemeColors.TextGreen, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            }
            if (showDifficultyPicker) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ChessAIDifficulty.entries.forEach { level ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(ChessThemeColors.SurfaceElevated)
                                .clickable {
                                    selectedDifficulty = level
                                    val session = manager.startComputerMatch(selectedTimeControl, selectedColorPref, level)
                                    onOpenMatch(session.id)
                                }
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text(level.localizedLabel(), color = ChessThemeColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                                Text(stringResource(R.string.chess_est_fide, level.displayRating), color = ChessThemeColors.TextSecondary, fontSize = 12.sp)
                            }
                            Text(
                                when (level) {
                                    ChessAIDifficulty.BEGINNER -> "♟"
                                    ChessAIDifficulty.INTERMEDIATE -> "♞"
                                    ChessAIDifficulty.ADVANCED -> "♛"
                                },
                                color = ChessThemeColors.TextGreen,
                                fontSize = 20.sp
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun ChessMatchScreen(
    session: ChessMatchSession,
    localNickname: String,
    ratingProfile: FideRatingProfile,
    manager: ChessSessionManager,
    onOpenMatch: (String) -> Unit,
    onBackToLobby: () -> Unit,
    onBackToChat: () -> Unit
) {
    var selectedSquare by remember(session.id) { mutableStateOf<ChessSquare?>(null) }
    var pendingPromotion by remember(session.id) { mutableStateOf<Pair<ChessSquare, ChessSquare>?>(null) }
    var isBoardFlipped by remember(session.id) { mutableStateOf(false) }
    var viewingPly by remember(session.id) { mutableStateOf<Int?>(null) }
    var showOptionsMenu by remember(session.id) { mutableStateOf(false) }
    var showResignConfirm by remember(session.id) { mutableStateOf(false) }

    val perspective = if (isBoardFlipped) session.localColor.opposite else session.localColor
    val isViewingLive = viewingPly == null || viewingPly == session.state.moveHistory.size
    val displayedState = remember(session.state, viewingPly) {
        val ply = viewingPly
        when {
            ply == null -> session.state
            ply == 0 -> ChessGameState.initial()
            ply <= session.state.moveHistory.size -> ChessGameState.fromFEN(session.state.moveHistory[ply - 1].fenAfter) ?: session.state
            else -> session.state
        }
    }
    val displayedLastMove = remember(session.state, viewingPly) {
        val ply = viewingPly
        if (ply != null) session.state.moveHistory.getOrNull(ply - 1)?.move
        else session.state.moveHistory.lastOrNull()?.move
    }
    val legalTargets = remember(session.state, selectedSquare, isViewingLive) {
        val sel = selectedSquare
        if (isViewingLive && sel != null) session.state.legalMovesFrom(sel).map { it.to }.toSet()
        else emptySet()
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                stringResource(R.string.chess_back_to_lobby_short),
                color = ChessThemeColors.TextSecondary,
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
                modifier = Modifier.clickable { onBackToLobby() }
            )
            Text(stringResource(R.string.chess_title), color = ChessThemeColors.TextPrimary, fontWeight = FontWeight.ExtraBold, fontSize = 15.sp)
            Text(session.timeControl.localizedLabel(), color = ChessThemeColors.TextGreen, fontWeight = FontWeight.Bold, fontSize = 12.sp)
        }

        val liveStatus = when {
            session.status == ChessMatchStatus.AWAITING_ACCEPT ->
                stringResource(R.string.chess_waiting_for, session.opponentName)
            session.status == ChessMatchStatus.DECLINED ->
                stringResource(R.string.chess_challenge_declined)
            session.status == ChessMatchStatus.FINISHED || session.state.outcome.isFinished -> when (val outcome = session.state.outcome) {
                is com.bitchat.android.chess.ChessGameOutcome.Win ->
                    if (outcome.winner == session.localColor) stringResource(R.string.chess_you_won)
                    else stringResource(R.string.chess_opponent_won, session.opponentName)
                is com.bitchat.android.chess.ChessGameOutcome.Draw -> stringResource(R.string.chess_draw)
                else -> stringResource(R.string.chess_title)
            }
            session.incomingDrawOfferPly != null ->
                stringResource(R.string.chess_offered_draw, session.opponentName)
            session.isLocalTurn -> stringResource(R.string.chess_your_turn)
            else -> stringResource(R.string.chess_opponent_turn, session.opponentName)
        }
        Text(
            text = liveStatus,
            color = ChessThemeColors.TextSecondary,
            fontSize = 12.sp,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 2.dp)
                .semantics { liveRegion = LiveRegionMode.Polite }
        )

        // Move strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(ChessThemeColors.Surface.copy(alpha = 0.7f))
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (session.state.moveHistory.isEmpty()) {
                Text(
                    if (session.status == ChessMatchStatus.AWAITING_ACCEPT) stringResource(R.string.chess_awaiting_opponent) else stringResource(R.string.chess_white_to_move),
                    color = ChessThemeColors.TextSecondary,
                    fontSize = 12.sp
                )
            } else {
                val activePly = viewingPly ?: session.state.moveHistory.size
                session.state.moveHistory.forEach { rec ->
                    val isCurrent = activePly == rec.ply
                    val prefix = if (rec.ply % 2 == 1) "${(rec.ply + 1) / 2}. " else ""
                    Text(
                        text = "$prefix${rec.san}",
                        color = if (isCurrent) ChessThemeColors.OnPrimary else ChessThemeColors.TextPrimary,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                        fontSize = 12.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(if (isCurrent) ChessThemeColors.PrimaryGreen else Color.Transparent)
                            .clickable { viewingPly = rec.ply }
                            .padding(horizontal = 5.dp, vertical = 2.dp)
                    )
                }
            }
        }

        PlayerBar(session, perspective.opposite, localNickname, ratingProfile)
        Spacer(Modifier.height(6.dp))

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 8.dp),
            contentAlignment = Alignment.Center
        ) {
            ChessBoardView(
                state = displayedState,
                perspective = perspective,
                isInteractive = isViewingLive && session.isLocalTurn,
                modifier = Modifier.fillMaxSize(),
                selectedSquare = if (isViewingLive) selectedSquare else null,
                legalTargets = legalTargets,
                lastMove = displayedLastMove,
                onTapSquare = { sq ->
                    val sel = selectedSquare
                    if (sel != null) {
                        val candidates = session.state.legalMovesFrom(sel).filter { it.to == sq }
                        if (candidates.isNotEmpty()) {
                            if (candidates.size > 1) {
                                pendingPromotion = sel to sq
                            } else {
                                manager.makeLocalMove(candidates.first(), session.id)
                                selectedSquare = null
                                viewingPly = null
                            }
                            return@ChessBoardView
                        }
                    }
                    val p = session.state.pieceAt(sq)
                    selectedSquare = if (p != null && p.color == session.localColor) {
                        if (selectedSquare == sq) null else sq
                    } else null
                }
            )

            PaperReveal(
                visible = session.incomingDrawOfferPly != null && session.status == ChessMatchStatus.ACTIVE,
                modifier = Modifier.align(Alignment.TopCenter),
                style = PaperRevealStyle.Overlay
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(ChessThemeColors.Surface)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        stringResource(R.string.chess_offered_draw, session.opponentName),
                        color = ChessThemeColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        modifier = Modifier.weight(1f).padding(end = 8.dp)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            stringResource(R.string.chess_accept),
                            color = ChessThemeColors.OnPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(ChessThemeColors.PrimaryGreen)
                                .clickable { manager.respondToDrawOffer(session.id, true) }
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                        Text(
                            stringResource(R.string.chess_decline),
                            color = ChessThemeColors.TextSecondary,
                            fontSize = 13.sp,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(ChessThemeColors.SurfaceElevated)
                                .clickable { manager.respondToDrawOffer(session.id, false) }
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }
            }

            // Promotion picker
            pendingPromotion?.let { (from, to) ->
                Column(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(ChessThemeColors.Surface.copy(alpha = 0.96f))
                        .padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(stringResource(R.string.chess_promote_pawn), color = ChessThemeColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        ChessPieceType.promotionChoices.forEach { promo ->
                            val spoken = when (promo) {
                                ChessPieceType.QUEEN -> stringResource(R.string.chess_promote_queen)
                                ChessPieceType.ROOK -> stringResource(R.string.chess_promote_rook)
                                ChessPieceType.BISHOP -> stringResource(R.string.chess_promote_bishop)
                                ChessPieceType.KNIGHT -> stringResource(R.string.chess_promote_knight)
                                else -> stringResource(R.string.chess_promote_pawn)
                            }
                            Box(
                                modifier = Modifier
                                    .size(52.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(ChessThemeColors.SurfaceElevated)
                                    .semantics {
                                        contentDescription = spoken
                                        role = Role.Button
                                    }
                                    .clickable {
                                        manager.makeLocalMove(ChessMove(from, to, promo), session.id)
                                        pendingPromotion = null
                                        selectedSquare = null
                                        viewingPly = null
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                ChessPieceGlyph(ChessPiece(session.localColor, promo), 34f)
                            }
                        }
                    }
                }
            }

            if (session.status == ChessMatchStatus.AWAITING_ACCEPT) {
                Column(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(ChessThemeColors.Surface.copy(alpha = 0.94f))
                        .padding(18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(stringResource(R.string.chess_waiting_for, session.opponentName), color = ChessThemeColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text(stringResource(R.string.chess_challenge_sent), color = ChessThemeColors.TextSecondary, fontSize = 13.sp)
                }
            } else if (session.status == ChessMatchStatus.FINISHED && isViewingLive) {
                GameOverCard(
                    session = session,
                    onRematch = { manager.requestRematch(session.id)?.let { onOpenMatch(it.id) } },
                    onLobby = onBackToLobby
                )
            } else if (session.status == ChessMatchStatus.DECLINED) {
                Column(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(ChessThemeColors.Surface.copy(alpha = 0.94f))
                        .padding(18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(stringResource(R.string.chess_challenge_declined), color = ChessThemeColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text(stringResource(R.string.chess_declined_game, session.opponentName), color = ChessThemeColors.TextSecondary, fontSize = 13.sp)
                    PaperButton(
                        text = stringResource(R.string.chess_back_to_lobby),
                        onClick = onBackToLobby,
                        style = PaperButtonStyle.Text
                    )
                }
            }
        }

        Spacer(Modifier.height(6.dp))
        PlayerBar(session, perspective, localNickname, ratingProfile)

        // Bottom bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(ChessThemeColors.Surface)
                .padding(vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            Box {
                Text(
                    stringResource(R.string.chess_options),
                    color = ChessThemeColors.TextSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clickable { showOptionsMenu = true }.padding(horizontal = 10.dp, vertical = 4.dp)
                )
                PaperDropdownMenu(
                    expanded = showOptionsMenu,
                    onDismissRequest = { showOptionsMenu = false },
                    actions = buildList {
                        add(
                            PaperMenuAction(
                                title = stringResource(R.string.chess_flip_board),
                                onClick = { isBoardFlipped = !isBoardFlipped }
                            )
                        )
                        if (session.status == ChessMatchStatus.ACTIVE && !session.state.outcome.isFinished) {
                            add(
                                PaperMenuAction(
                                    title = stringResource(R.string.chess_offer_draw),
                                    onClick = { manager.offerDraw(session.id) }
                                )
                            )
                            add(
                                PaperMenuAction(
                                    title = stringResource(R.string.chess_resign),
                                    isDestructive = true,
                                    onClick = { showResignConfirm = true }
                                )
                            )
                        }
                    }
                )
            }
            if (showResignConfirm) {
                PaperAlertDialog(
                    onDismissRequest = { showResignConfirm = false },
                    title = stringResource(R.string.chess_resign_match),
                    text = stringResource(R.string.chess_resign_confirm),
                    confirm = PaperDialogAction(
                        text = stringResource(R.string.chess_resign),
                        onClick = { showResignConfirm = false; manager.resign(session.id) },
                        style = PaperButtonStyle.Destructive
                    ),
                    dismiss = PaperDialogAction(
                        text = stringResource(R.string.chess_cancel),
                        onClick = { showResignConfirm = false },
                        style = PaperButtonStyle.Text
                    )
                )
            }
            Text(
                stringResource(R.string.chess_chat),
                color = ChessThemeColors.TextSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clickable { onBackToChat() }.padding(horizontal = 10.dp, vertical = 4.dp)
            )
            val curPly = viewingPly ?: session.state.moveHistory.size
            Text(
                stringResource(R.string.chess_back),
                color = if (curPly > 0) ChessThemeColors.TextPrimary else ChessThemeColors.TextSecondary.copy(alpha = 0.4f),
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clickable(enabled = curPly > 0) { viewingPly = curPly - 1 }
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            )
            val canFwd = viewingPly != null && viewingPly!! < session.state.moveHistory.size
            Text(
                stringResource(R.string.chess_forward),
                color = if (canFwd) ChessThemeColors.TextPrimary else ChessThemeColors.TextSecondary.copy(alpha = 0.4f),
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clickable(enabled = canFwd) {
                        val next = (viewingPly ?: 0) + 1
                        viewingPly = if (next >= session.state.moveHistory.size) null else next
                    }
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            )
        }
    }
}

@Composable
private fun PlayerBar(
    session: ChessMatchSession,
    color: ChessColor,
    localNickname: String,
    ratingProfile: FideRatingProfile
) {
    val isLocal = color == session.localColor
    val name = if (isLocal) localNickname else if (session.isComputerGame) stringResource(R.string.chess_computer, session.aiDifficulty?.localizedLabel() ?: session.opponentName) else session.opponentName
    val rating = if (isLocal) ratingProfile.stats(session.timeControl.category).rating else session.opponentRating
    val remainingMs = if (color == ChessColor.WHITE) session.whiteRemainingMs else session.blackRemainingMs
    val isTicking = session.status == ChessMatchStatus.ACTIVE && !session.state.outcome.isFinished && session.state.activeColor == color
    val captured = session.state.capturedPiecesBy(color)
    val adv = session.state.materialAdvantage(color)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(ChessThemeColors.Surface)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(if (color == ChessColor.WHITE) Color(0xFFEBEBEB) else Color(0xFF383838)),
            contentAlignment = Alignment.Center
        ) {
            Text(if (color == ChessColor.WHITE) "♔" else "♚", fontSize = 20.sp, color = if (color == ChessColor.WHITE) Color.Black else Color.White)
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(name, color = ChessThemeColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("($rating)", color = ChessThemeColors.TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(captured.take(10).joinToString("") { it.unicodeSymbol }, color = ChessThemeColors.TextSecondary, fontSize = 11.sp)
                if (adv > 0) {
                    Text("+$adv", color = ChessThemeColors.TextGreen, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        if (!session.timeControl.isUnlimited) {
            val isLow = remainingMs < 30_000
            val bg = when {
                isTicking && isLow -> ChessThemeColors.CheckRed
                isTicking -> ChessThemeColors.TextPrimary
                else -> ChessThemeColors.SurfaceElevated
            }
            val fg = when {
                isTicking && isLow -> ChessThemeColors.OnPrimary
                isTicking -> ChessThemeColors.OnInk
                else -> ChessThemeColors.TextSecondary
            }
            val totalSec = maxOf(0, (remainingMs + 999) / 1000)
            Text(
                text = String.format("%d:%02d", totalSec / 60, totalSec % 60),
                color = fg,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 16.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .background(bg)
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            )
        }
    }
}

@Composable
private fun GameOverCard(session: ChessMatchSession, onRematch: () -> Unit, onLobby: () -> Unit) {
    val title = when (val o = session.state.outcome) {
        is ChessGameOutcome.Ongoing -> ""
        is ChessGameOutcome.Draw -> stringResource(R.string.chess_draw)
        is ChessGameOutcome.Win -> if (o.winner == session.localColor) {
            stringResource(R.string.chess_you_won)
        } else {
            val opponent = if (session.isComputerGame) {
                stringResource(R.string.chess_computer, session.aiDifficulty?.localizedLabel() ?: session.opponentName)
            } else {
                session.opponentName
            }
            stringResource(R.string.chess_opponent_won, opponent)
        }
    }
    val reason = when (val o = session.state.outcome) {
        is ChessGameOutcome.Win -> o.reason
        is ChessGameOutcome.Draw -> o.reason
        else -> null
    }
    val subtitle = when (reason) {
        ChessTerminationReason.CHECKMATE -> stringResource(R.string.chess_by_checkmate)
        ChessTerminationReason.STALEMATE -> stringResource(R.string.chess_by_stalemate)
        ChessTerminationReason.INSUFFICIENT_MATERIAL -> stringResource(R.string.chess_by_insufficient_material)
        ChessTerminationReason.FIFTY_MOVE_RULE -> stringResource(R.string.chess_by_fifty_move)
        ChessTerminationReason.THREEFOLD_REPETITION -> stringResource(R.string.chess_by_threefold)
        ChessTerminationReason.RESIGNATION -> stringResource(R.string.chess_by_resignation)
        ChessTerminationReason.DRAW_AGREEMENT -> stringResource(R.string.chess_by_agreement)
        ChessTerminationReason.TIMEOUT -> stringResource(R.string.chess_on_time)
        ChessTerminationReason.TIMEOUT_INSUFFICIENT_MATERIAL -> stringResource(R.string.chess_timeout_insufficient)
        null -> ""
    }

    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(ChessThemeColors.Surface.copy(alpha = 0.95f))
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(title, color = ChessThemeColors.TextPrimary, fontWeight = FontWeight.ExtraBold, fontSize = 20.sp)
        Text(subtitle, color = ChessThemeColors.TextSecondary, fontSize = 13.sp)
        session.localRatingUpdate?.let { upd ->
            val sign = if (upd.delta >= 0) "+" else ""
            Text(
                stringResource(R.string.chess_rating_update, upd.oldRating, upd.newRating, sign, upd.delta, upd.kFactor),
                color = if (upd.delta >= 0) ChessThemeColors.TextGreen else ChessThemeColors.CheckRed,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(ChessThemeColors.SurfaceElevated)
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PaperButton(
                text = stringResource(R.string.chess_rematch),
                onClick = onRematch
            )
            PaperButton(
                text = stringResource(R.string.chess_lobby),
                onClick = onLobby,
                style = PaperButtonStyle.Secondary
            )
        }
    }
}

@Composable
private fun ChessTimeControl.localizedLabel(): String = when {
    isUnlimited -> stringResource(R.string.chess_unlimited)
    incrementSeconds == 0 -> stringResource(R.string.chess_minutes, initialSeconds / 60)
    else -> stringResource(R.string.chess_time_increment, initialSeconds / 60, incrementSeconds)
}

@Composable
private fun ChessColorPreference.localizedName(): String = stringResource(
    when (this) {
        ChessColorPreference.WHITE -> R.string.chess_color_white
        ChessColorPreference.RANDOM -> R.string.chess_color_random
        ChessColorPreference.BLACK -> R.string.chess_color_black
    }
)

@Composable
private fun ChessRatingCategory.localizedName(): String = stringResource(
    when (this) {
        ChessRatingCategory.BULLET -> R.string.chess_bullet
        ChessRatingCategory.BLITZ -> R.string.chess_blitz
        ChessRatingCategory.RAPID -> R.string.chess_rapid
        ChessRatingCategory.CLASSICAL -> R.string.chess_classical
    }
)

@Composable
private fun ChessAIDifficulty.localizedLabel(): String = stringResource(
    when (this) {
        ChessAIDifficulty.BEGINNER -> R.string.chess_beginner
        ChessAIDifficulty.INTERMEDIATE -> R.string.chess_intermediate
        ChessAIDifficulty.ADVANCED -> R.string.chess_advanced
    }
)
