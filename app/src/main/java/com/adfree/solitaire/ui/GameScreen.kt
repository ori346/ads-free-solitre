package com.adfree.solitaire.ui

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import com.adfree.solitaire.GameViewModel
import com.adfree.solitaire.audio.SoundEffects
import com.adfree.solitaire.config.DefaultGameConfig
import com.adfree.solitaire.config.DefaultUiConfig
import com.adfree.solitaire.config.UiConfig
import com.adfree.solitaire.game.Engine
import com.adfree.solitaire.game.GameState
import com.adfree.solitaire.game.Pile
import com.adfree.solitaire.game.SolverMove
import com.adfree.solitaire.ui.board.DragOverlay
import com.adfree.solitaire.ui.board.FlightOverlay
import com.adfree.solitaire.ui.board.HintArcOverlay
import com.adfree.solitaire.ui.board.ScorePopup
import com.adfree.solitaire.ui.board.ScorePopupOverlay
import com.adfree.solitaire.ui.board.TableauGrid
import com.adfree.solitaire.ui.board.TopPlayRow
import com.adfree.solitaire.ui.board.popupAnchorFor
import com.adfree.solitaire.ui.board.rememberBoardGestureState
import com.adfree.solitaire.ui.dialogs.ConfirmDealDialog
import com.adfree.solitaire.ui.dialogs.HelpDialog
import com.adfree.solitaire.ui.dialogs.SettingsDialog
import com.adfree.solitaire.ui.dialogs.SolverDialog
import com.adfree.solitaire.ui.dialogs.StatsDialog
import com.adfree.solitaire.ui.dialogs.WinDialog
import com.adfree.solitaire.ui.hud.BottomControlPill
import com.adfree.solitaire.ui.hud.StatusBannerOverlay
import com.adfree.solitaire.ui.hud.TopHudBar
import com.adfree.solitaire.ui.hud.WinConfettiOverlay
import com.adfree.solitaire.ui.theme.tablePalette
import kotlinx.coroutines.delay

private const val TAB_TOP_SCORES = 0

/**
 * Top-level Solitaire screen orchestrating the HUD, playable card board, gesture/flight overlays,
 * celebratory effects, and modal dialogs.
 */
@Composable
fun GameScreen(
    vm: GameViewModel,
    dark: Boolean,
    config: UiConfig = DefaultUiConfig,
) = CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
    val s = vm.state
    val settings = vm.settings
    val hint = vm.hint
    val gestureState = rememberBoardGestureState(
        vm = vm,
        config = config,
        hapticsEnabled = settings.haptics,
        soundEnabled = settings.soundEnabled,
    )

    var prevObservedState by remember { mutableStateOf(s) }
    var flippedCardIds by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var scorePopup by remember { mutableStateOf<ScorePopup?>(null) }
    var nextPopupId by remember { mutableIntStateOf(0) }
    var showSettings by remember { mutableStateOf(false) }
    var showStats by remember { mutableStateOf(false) }
    var showHelp by remember { mutableStateOf(false) }
    var statsInitialTab by remember { mutableIntStateOf(TAB_TOP_SCORES) }
    var confirmNew by remember { mutableStateOf(false) }

    LaunchedEffect(s) {
        val prev = prevObservedState
        prevObservedState = s
        if (prev !== s) {
            gestureState.handleAutoCompleteFlight(prev, s)

            val newlyFlipped = detectNewlyFlippedTableauCards(prev, s)
            flippedCardIds = newlyFlipped

            val inferred = Engine.inferMove(prev, s)
            val scoreDelta = s.score - prev.score
            if (settings.scorePopups && scoreDelta > 0 && !settings.zenMode && s.moves > prev.moves) {
                val destPile = when (inferred) {
                    is SolverMove.Move -> inferred.to
                    SolverMove.Draw -> Pile.Waste
                    null -> null
                }
                val anchor = destPile?.let { gestureState.popupAnchorFor(it) }
                if (anchor != null) {
                    nextPopupId++
                    scorePopup = ScorePopup(id = nextPopupId, delta = scoreDelta, anchor = anchor)
                }
            }

            if (settings.soundEnabled && s.moves > prev.moves) {
                when {
                    s.isWon -> SoundEffects.playWin(true)
                    inferred is SolverMove.Move && inferred.to is Pile.Foundation -> {
                        val rank = s.pile(inferred.to).lastOrNull()?.rank ?: 1
                        SoundEffects.playFoundationChime(true, rank)
                    }
                    newlyFlipped.isNotEmpty() -> SoundEffects.playCardFlip(true)
                    else -> SoundEffects.playCardMove(true)
                }
            }
        }
    }

    LaunchedEffect(hint, vm.noMoves, vm.hintTrigger, config.animation.hintDisplayDurationMs) {
        if (hint != null || vm.noMoves) {
            delay(config.animation.hintDisplayDurationMs)
            vm.clearHint()
        }
    }

    LaunchedEffect(vm.debugBanner, config.animation.debugBannerDurationMs) {
        if (vm.debugBanner != null) {
            delay(config.animation.debugBannerDurationMs)
            vm.clearDebugBanner()
        }
    }

    val palette = tablePalette(settings.tableTheme)
    val tableColor = if (dark) palette.tableDark else palette.tableLight

    Scaffold(
        containerColor = tableColor,
        topBar = {
            TopHudBar(
                score = s.score,
                moves = s.moves,
                elapsed = vm.elapsed,
                dark = dark,
                tableTheme = settings.tableTheme,
                zenMode = settings.zenMode,
                isDailyChallenge = vm.isDailyChallenge,
                onShowScores = {
                    statsInitialTab = TAB_TOP_SCORES
                    showStats = true
                },
                onShowHelp = { showHelp = true },
                onShowSettings = { showSettings = true },
            )
        },
        bottomBar = {
            BottomControlPill(
                vm = vm,
                dark = dark,
                animConfig = config.animation,
                onNewGame = { confirmNew = true },
            )
        },
    ) { pad ->
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .padding(pad)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .onGloballyPositioned { gestureState.boardPos = it.positionInWindow() }
                .then(
                    if (settings.tapEmptyToDraw) {
                        Modifier.pointerInput(Unit) {
                            detectTapGestures { gestureState.onStockTap() }
                        }
                    } else {
                        Modifier
                    },
                ),
        ) {
            val layout = config.layout
            val colCount = DefaultGameConfig.rules.tableauColumnCount
            val widthBoundCardW = (maxWidth - layout.boardGap * (colCount + 1)) / colCount
            val heightBoundCardW = maxHeight / layout.maxBoardHeightWidthRatio
            val cardW = minOf(widthBoundCardW, heightBoundCardW)
            val cardH = cardW * layout.cardAspectRatio
            val density = LocalDensity.current
            val cardWpx = with(density) { cardW.toPx() }
            val cardHpx = with(density) { cardH.toPx() }

            SideEffect {
                gestureState.cardWpx = cardWpx
                gestureState.cardHpx = cardHpx
            }

            val activeDragTarget = gestureState.drag?.let { gestureState.findActiveDropTarget(it) }

            Column(
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = layout.boardGap, vertical = layout.boardVerticalPadding),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                TopPlayRow(
                    state = s,
                    gestureState = gestureState,
                    hint = hint,
                    activeDragTarget = activeDragTarget,
                    cardW = cardW,
                    cardH = cardH,
                    cardWpx = cardWpx,
                    back = settings.cardBack,
                    dark = dark,
                    leftHanded = settings.leftHanded,
                    fourColor = settings.fourColor,
                    layout = layout,
                )

                TableauGrid(
                    state = s,
                    gestureState = gestureState,
                    hint = hint,
                    activeDragTarget = activeDragTarget,
                    cardW = cardW,
                    cardH = cardH,
                    cardHpx = cardHpx,
                    back = settings.cardBack,
                    dark = dark,
                    fourColor = settings.fourColor,
                    layout = layout,
                    flippedCardIds = flippedCardIds,
                )
            }

            if (settings.hintArrow) {
                HintArcOverlay(
                    hint = hint,
                    gestureState = gestureState,
                    cardWpx = cardWpx,
                    cardHpx = cardHpx,
                )
            }

            FlightOverlay(
                gestureState = gestureState,
                cardW = cardW,
                cardH = cardH,
                back = settings.cardBack,
                dark = dark,
                fourColor = settings.fourColor,
                layout = layout,
            )

            DragOverlay(
                drag = gestureState.drag,
                activeDragTarget = activeDragTarget,
                cardW = cardW,
                cardH = cardH,
                back = settings.cardBack,
                dark = dark,
                fourColor = settings.fourColor,
                layout = layout,
            )

            if (settings.scorePopups) {
                ScorePopupOverlay(
                    popup = scorePopup,
                    onFinished = { finishedId ->
                        if (scorePopup?.id == finishedId) scorePopup = null
                    },
                )
            }

            StatusBannerOverlay(
                noMoves = vm.noMoves,
                debugBanner = vm.debugBanner,
                modifier = Modifier.align(Alignment.BottomCenter),
            )

            if (vm.showWin && !vm.solvedBySolver) {
                WinConfettiOverlay(animConfig = config.animation)
            }
        }
    }

    vm.solverDialogState?.let { solverState ->
        SolverDialog(
            dialogState = solverState,
            canRestartDeal = vm.canRestartDeal,
            activeStreak = if (!s.isWon) vm.stats.streak else 0,
            onShowOneMove = { vm.showOneWinningMove() },
            onWatchSolution = { vm.watchSolverSolution() },
            onReturnToSolvable = { vm.returnToLastSolvablePoint() },
            onRestartDeal = { vm.restartDeal() },
            onNewDeal = { vm.newGame() },
            onDismiss = { vm.dismissSolverDialog() },
        )
    }

    if (confirmNew) {
        ConfirmDealDialog(
            canUndo = vm.canUndo,
            activeStreak = if (s.moves > 0 && !s.isWon) vm.stats.streak else 0,
            currentDealCode = vm.currentDealCode,
            isDailyChallenge = vm.isDailyChallenge,
            onNewDeal = {
                confirmNew = false
                vm.newGame()
            },
            onRestartDeal = {
                confirmNew = false
                vm.restartDeal()
            },
            onDailyChallenge = {
                confirmNew = false
                vm.startDailyChallenge()
            },
            onPlaySeedCode = { code ->
                val ok = vm.startSeededDeal(code)
                if (ok) confirmNew = false
                ok
            },
            onDismiss = { confirmNew = false },
        )
    }

    if (vm.showWin) {
        WinDialog(
            score = s.score,
            moves = s.moves,
            elapsed = vm.elapsed,
            streak = vm.stats.streak,
            rank = vm.lastWinRank,
            solvedBySolver = vm.solvedBySolver,
            onPlayAgain = { vm.newGame() },
            onTopScores = {
                vm.dismissWin()
                statsInitialTab = TAB_TOP_SCORES
                showStats = true
            },
            onDismiss = { vm.dismissWin() },
        )
    }

    if (showStats) {
        StatsDialog(
            stats = vm.stats,
            initialTab = statsInitialTab,
            onDismiss = { showStats = false },
        )
    }

    if (showHelp) {
        HelpDialog(onDismiss = { showHelp = false })
    }

    if (showSettings) {
        SettingsDialog(
            settings = settings,
            currentDrawCount = s.drawCount,
            dark = dark,
            onUpdateSettings = { vm.updateSettings(it) },
            onShowLeaderboard = {
                showSettings = false
                statsInitialTab = TAB_TOP_SCORES
                showStats = true
            },
            onDismiss = { showSettings = false },
        )
    }
}

private fun detectNewlyFlippedTableauCards(prev: GameState, curr: GameState): Set<Int> {
    if (curr.moves <= prev.moves) return emptySet()
    val prevFaceDownIds = HashSet<Int>()
    for (col in prev.tableau) {
        for (card in col) {
            if (!card.faceUp) prevFaceDownIds.add(card.id)
        }
    }
    if (prevFaceDownIds.isEmpty()) return emptySet()
    val flipped = HashSet<Int>()
    for (col in curr.tableau) {
        val top = col.lastOrNull()
        if (top != null && top.faceUp && top.id in prevFaceDownIds) {
            flipped.add(top.id)
        }
    }
    return flipped
}
