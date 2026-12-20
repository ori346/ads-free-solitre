package com.adfree.solitaire

import android.app.Application
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.adfree.solitaire.config.DefaultGameConfig
import com.adfree.solitaire.config.DefaultUiConfig
import com.adfree.solitaire.data.ScoreEntry
import com.adfree.solitaire.data.Settings
import com.adfree.solitaire.data.Storage
import com.adfree.solitaire.data.TapPriority
import com.adfree.solitaire.game.Engine
import com.adfree.solitaire.game.GameDealer
import com.adfree.solitaire.game.GameState
import com.adfree.solitaire.game.Hint
import com.adfree.solitaire.game.LastSolvablePoint
import com.adfree.solitaire.game.Pile
import com.adfree.solitaire.game.SolitaireSolver
import com.adfree.solitaire.game.SolverMove
import com.adfree.solitaire.game.TapCycleTracker
import com.adfree.solitaire.game.UndoRedoHistory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

/** UI state for the interactive board solvability check dialog. */
sealed interface SolverDialogState {
    /** Solver is actively searching for a winning sequence on a background thread. */
    data object Checking : SolverDialogState

    /** Board is solvable with [winningMoves] leading to victory. */
    data class Solvable(
        val winningMoves: List<SolverMove>,
        val exploredStates: Int,
    ) : SolverDialogState

    /** No winning sequence was found within the search budget, optionally with the last solvable history point. */
    data class Unsolvable(
        val exploredStates: Int,
        val lastSolvablePoint: LastSolvablePoint? = null,
    ) : SolverDialogState
}

/**
 * ViewModel orchestrating active gameplay state, undo/redo history, tap cycling, hints,
 * auto-complete animation, persistence, and player statistics.
 */
class GameViewModel(app: Application) : AndroidViewModel(app) {
    private val store = Storage(app)
    private val undoHistory = UndoRedoHistory<GameState>(DefaultGameConfig.rules.maxUndoHistory)
    private val tapCycleTracker = TapCycleTracker()

    var settings by mutableStateOf(store.loadSettings().also { Engine.debugMode = it.debugMode })
        private set
    var stats by mutableStateOf(store.loadStats())
        private set
    var debugBanner by mutableStateOf<String?>(null)
        private set
    var currentDealSeed by mutableStateOf<Long?>(null)
        private set
    var isDailyChallenge by mutableStateOf(false)
        private set
    var state by mutableStateOf(dealNewGame())
        private set
    var elapsed by mutableLongStateOf(0L)
        private set
    var hint by mutableStateOf<Hint?>(null)
        private set
    var hintTrigger by mutableIntStateOf(0)
        private set
    var noMoves by mutableStateOf(false)
        private set
    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set
    var autoCompleting by mutableStateOf(false)
        private set
    var solverDialogState by mutableStateOf<SolverDialogState?>(null)
        private set
    var solverPlaying by mutableStateOf(false)
        private set
    var solverPaused by mutableStateOf(false)
        private set
    var solverFastSpeed by mutableStateOf(false)
        private set
    var solverCurrentStep by mutableIntStateOf(0)
        private set
    var solverTotalSteps by mutableIntStateOf(0)
        private set
    var isKnownDeadEnd by mutableStateOf(false)
        private set
    var lastSolverMove by mutableStateOf<SolverMove?>(null)
        private set
    var lastSolverReverseMove by mutableStateOf<SolverMove?>(null)
        private set
    var solvedBySolver by mutableStateOf(false)
        private set
    var showWin by mutableStateOf(false)
        private set
    var lastWinRank by mutableStateOf<Int?>(null)
        private set

    private var initialDeal: GameState? = null
    private var autoCompletable by mutableStateOf(false)
    private var hintCycleIndex = 0
    private var active = false
    private var dealForfeitedToSolver = false
    private var solverPlaybackMoves: List<SolverMove> = emptyList()
    private val solvabilityCache = ConcurrentHashMap<Long, Boolean>()
    private var autoJob: Job? = null
    private var solverSearchJob: Job? = null
    private var solverPlaybackJob: Job? = null
    private var backgroundCacheJob: Job? = null
    private var saveJob: Job? = null

    private val isBusyWithAutomation: Boolean get() = autoCompleting || solverPlaying

    /** True when the current deal has progress that can be reset back to its initial layout. */
    val canRestartDeal: Boolean get() = !undoHistory.isEmpty() || (initialDeal != null && state.moves > 0)

    /** 6-character shareable deal code for the current deal, if seeded. */
    val currentDealCode: String? get() = currentDealSeed?.let { GameDealer.encodeDealCode(it) }

    init {
        store.loadGame()?.let { (g, t, h) ->
            if (!g.isWon) {
                state = g
                elapsed = t
                undoHistory.loadHistory(h)
                canUndo = undoHistory.canUndo
                initialDeal = store.loadInitialDeal() ?: undoHistory.firstOrNull()
                val (loadedSeed, loadedDaily) = store.loadDealMeta()
                currentDealSeed = loadedSeed
                isDailyChallenge = loadedDaily
            }
        }
        if (initialDeal == null && state.moves == 0) initialDeal = state
        initialDeal?.let { solvabilityCache[Engine.safeBoardHash(it)] = true }
        refreshAutoCompletable()
        refreshDeadEndIndicator()
        maybeAutoComplete()
        viewModelScope.launch {
            while (true) {
                delay(DefaultGameConfig.rules.timerTickMs)
                if (active && state.moves > 0 && !state.isWon) elapsed++
            }
        }
    }

    private fun dealNewGame(
        seed: Long = GameDealer.randomDealSeed(),
        daily: Boolean = false,
    ): GameState {
        var rejectedCount = 0
        val dealt = Engine.newGame(
            drawCount = settings.drawCount,
            random = kotlin.random.Random(seed),
            debug = settings.debugMode,
            onUnsolvableDeal = { attempt, _ ->
                rejectedCount++
                if (settings.debugMode) {
                    Log.d(
                        SOLVER_LOG_TAG,
                        "Unsolvable deal drawn on attempt #$attempt (drawCount=${settings.drawCount}) — redrawing...",
                    )
                }
            },
        )
        currentDealSeed = seed
        isDailyChallenge = daily
        debugBanner = if (settings.debugMode && rejectedCount > 0) {
            "Debug: Skipped $rejectedCount unsolvable deal${if (rejectedCount > 1) "s" else ""} before dealing this solvable board"
        } else {
            null
        }
        return dealt
    }

    /** Dismisses any active debug deal-rejection banner. */
    fun clearDebugBanner() {
        debugBanner = null
    }

    /** Updates foreground activity state and persists the current game when backgrounded. */
    fun setActive(a: Boolean) {
        active = a
        if (!a) saveImmediate()
    }

    private fun save() {
        val stateSnapshot = state
        val elapsedSnapshot = elapsed
        val historySnapshot = undoHistory.toList()
        val initialSnapshot = initialDeal
        val seedSnapshot = currentDealSeed
        val dailySnapshot = isDailyChallenge
        saveJob?.cancel()
        saveJob = viewModelScope.launch(Dispatchers.IO) {
            store.saveGame(
                stateSnapshot,
                elapsedSnapshot,
                historySnapshot,
                initialSnapshot,
                dealSeed = seedSnapshot,
                isDailyChallenge = dailySnapshot,
            )
        }
    }

    private fun saveImmediate() {
        saveJob?.cancel()
        saveJob = null
        store.saveGame(
            state,
            elapsed,
            undoHistory.toList(),
            initialDeal,
            dealSeed = currentDealSeed,
            isDailyChallenge = isDailyChallenge,
        )
    }

    private fun cacheSolvability(hash: Long, solvable: Boolean) {
        if (solvabilityCache.size >= MAX_SOLVABILITY_CACHE_SIZE && !solvabilityCache.containsKey(hash)) {
            solvabilityCache.clear()
            initialDeal?.let { solvabilityCache[Engine.safeBoardHash(it)] = true }
        }
        solvabilityCache[hash] = solvable
    }

    private fun apply(next: GameState?, clearTapCycle: Boolean = true): Boolean {
        if (next == null || isBusyWithAutomation) return false
        commit(next, clearTapCycle)
        return true
    }

    private fun commit(next: GameState, clearTapCycle: Boolean = true) {
        if (clearTapCycle) tapCycleTracker.clear()
        val prev = state
        undoHistory.record(prev)
        canUndo = undoHistory.canUndo
        canRedo = undoHistory.canRedo
        state = next
        clearHintState()
        if (!isBusyWithAutomation) {
            refreshAutoCompletable()
            refreshDeadEndIndicator()
            scheduleBackgroundSolvabilityProbe(prev, next)
        }
        if (next.isWon) onWin()
        if (!isBusyWithAutomation) save()
        if (!solverPlaying) maybeAutoComplete()
    }

    private fun refreshDeadEndIndicator() {
        if (!settings.solverEnabled || !settings.deadEndIndicator || state.isWon) {
            isKnownDeadEnd = false
            return
        }
        val hash = Engine.safeBoardHash(state)
        isKnownDeadEnd = solvabilityCache[hash] == false || SolitaireSolver.hasStructuralDeadlock(state)
    }

    private fun scheduleBackgroundSolvabilityProbe(prev: GameState, next: GameState) {
        if (!settings.solverEnabled || next.isWon) return
        if (prev.foundations == next.foundations && prev.tableau == next.tableau) return
        val hash = Engine.safeBoardHash(next)
        if (solvabilityCache.containsKey(hash)) return
        backgroundCacheJob?.cancel()
        val solverConfig = DefaultGameConfig.solver
        backgroundCacheJob = viewModelScope.launch(Dispatchers.Default) {
            delay(BACKGROUND_PROBE_DEBOUNCE_MS)
            val result = Engine.solveOmniscient(
                initial = next,
                maxStates = solverConfig.defaultMaxStates,
                maxDurationMs = solverConfig.binarySearchMaxDurationMs,
                stopOnFirstSolution = true,
                isCancelled = { !isActive },
            )
            if (isActive) {
                if (result.isSolvable) {
                    cacheSolvability(hash, true)
                } else if (SolitaireSolver.hasStructuralDeadlock(next)) {
                    cacheSolvability(hash, false)
                }
                withContext(Dispatchers.Main) {
                    if (state === next) refreshDeadEndIndicator()
                }
            }
        }
    }

    private fun clearHintState() {
        hint = null
        hintCycleIndex = 0
        noMoves = false
    }

    private fun maybeAutoComplete() {
        if (settings.autoComplete && canAutoComplete) autoComplete()
    }

    private fun onWin() {
        if (dealForfeitedToSolver) {
            solvedBySolver = true
            lastWinRank = null
            undoHistory.clear()
            canUndo = false
            canRedo = false
            showWin = true
            return
        }
        val entry = ScoreEntry(
            score = state.score,
            moves = state.moves,
            timeSec = elapsed,
            dateMillis = System.currentTimeMillis(),
            drawCount = state.drawCount,
        )
        val (updatedStats, rank) = stats.recordWin(entry, DefaultGameConfig.rules.leaderboardSize)
        stats = updatedStats
        lastWinRank = rank
        store.saveStats(stats)
        undoHistory.clear()
        canUndo = false
        canRedo = false
        solvedBySolver = false
        showWin = true
    }

    /** Hides the victory dialog while keeping the won board visible. */
    fun dismissWin() {
        showWin = false
    }

    /** Starts a fresh solvable deal using the configured draw count. */
    fun newGame() {
        solvabilityCache.clear()
        resetToDeal(dealNewGame())
    }

    /** Starts today's deterministic offline Daily Challenge deal for the configured draw count. */
    fun startDailyChallenge() {
        val dailySeed = GameDealer.dailyChallengeSeed(drawCount = settings.drawCount)
        solvabilityCache.clear()
        resetToDeal(dealNewGame(seed = dailySeed, daily = true))
    }

    /** Starts a deterministic deal from a user-entered 6-character deal [code]. Returns false if invalid. */
    fun startSeededDeal(code: String): Boolean {
        val seed = GameDealer.decodeDealCode(code) ?: return false
        solvabilityCache.clear()
        resetToDeal(dealNewGame(seed = seed, daily = false))
        return true
    }

    /** Restarts the current deal from its initial card layout. */
    fun restartDeal() {
        if (undoHistory.isEmpty() && (initialDeal == null || state.moves == 0)) return
        val first = initialDeal ?: undoHistory.firstOrNull() ?: state
        resetToDeal(first)
    }

    private fun resetToDeal(nextDeal: GameState) {
        autoJob?.cancel()
        autoJob = null
        solverSearchJob?.cancel()
        solverSearchJob = null
        solverPlaybackJob?.cancel()
        solverPlaybackJob = null
        backgroundCacheJob?.cancel()
        backgroundCacheJob = null
        solvabilityCache.clear()
        autoCompleting = false
        solverPlaying = false
        solverPaused = false
        solverPlaybackMoves = emptyList()
        solverDialogState = null
        lastSolverMove = null
        lastSolverReverseMove = null
        solverCurrentStep = 0
        solverTotalSteps = 0
        isKnownDeadEnd = false
        tapCycleTracker.clear()
        if (state.moves > 0 && !state.isWon && !dealForfeitedToSolver) {
            stats = stats.recordLoss()
            store.saveStats(stats)
        }
        dealForfeitedToSolver = false
        solvedBySolver = false
        undoHistory.clear()
        canUndo = false
        canRedo = false
        state = nextDeal
        initialDeal = nextDeal
        solvabilityCache[Engine.safeBoardHash(nextDeal)] = true
        refreshAutoCompletable()
        refreshDeadEndIndicator()
        elapsed = 0L
        clearHintState()
        showWin = false
        lastWinRank = null
        save()
    }

    /** Reverts the most recent player move when available. */
    fun undo() {
        if (isBusyWithAutomation || state.isWon) return
        val prev = undoHistory.undo(state) ?: return
        applyHistoryNavigation(prev)
    }

    /** Reapplies the most recently undone move when available. */
    fun redo() {
        if (isBusyWithAutomation || state.isWon) return
        val next = undoHistory.redo(state) ?: return
        applyHistoryNavigation(next)
    }

    private fun applyHistoryNavigation(targetState: GameState) {
        tapCycleTracker.clear()
        state = targetState
        refreshAutoCompletable()
        refreshDeadEndIndicator()
        canUndo = undoHistory.canUndo
        canRedo = undoHistory.canRedo
        clearHintState()
        save()
    }

    /** Draws from stock or recycles waste into stock. Returns true when state changed. */
    fun draw(): Boolean = apply(Engine.draw(state))

    /** Attempts a direct move from [from] at [index] onto [to]. Returns true if legal and applied. */
    fun move(from: Pile, index: Int, to: Pile): Boolean = apply(Engine.move(state, from, index, to))

    /**
     * Returns `(bestTableau, foundation)` when [TapPriority.MAX_SCORE_TWO_STEP] is enabled and
     * tapping [pile] at [index] can score +15 via Waste -> Tableau -> Foundation in 2 moves.
     */
    fun resolveTwoStepTap(pile: Pile, index: Int): Pair<Pile.Tableau, Pile.Foundation>? {
        if (isBusyWithAutomation || settings.tapPriority != TapPriority.MAX_SCORE_TWO_STEP) return null
        return Engine.resolveTwoStepWasteToFoundation(state, pile, index)
    }

    /** Resolves a tap on [pile] at [index], cycling away from already-visited destinations. */
    fun resolveTapMove(pile: Pile, index: Int): Pair<Int, Pile>? =
        tapCycleTracker.resolveTapMove(
            state = state,
            pile = pile,
            index = index,
            preferTableau = settings.tapPriority == TapPriority.TABLEAU_FIRST,
        )

    /** Executes a resolved tap move and updates tap-cycle state so repeated taps cycle alternatives. */
    fun tapMove(from: Pile, resolvedIndex: Int, to: Pile): Boolean {
        val prevState = state
        val next = Engine.move(prevState, from, resolvedIndex, to)
        if (!apply(next, clearTapCycle = false)) return false
        if (state.isWon) {
            tapCycleTracker.clear()
        } else {
            tapCycleTracker.recordMove(
                stateBeforeMove = prevState,
                from = from,
                resolvedIndex = resolvedIndex,
                to = to,
                preferTableau = settings.tapPriority == TapPriority.TABLEAU_FIRST,
            )
        }
        return true
    }

    /** Tap a card: sends it (or its parent stack) to the smartest legal destination. */
    fun tap(pile: Pile, index: Int): Boolean {
        if (pile == Pile.Stock) return draw()
        resolveTwoStepTap(pile, index)?.let { (tableau, foundation) ->
            if (!move(pile, index, tableau)) return false
            val tableauTopIdx = state.pile(tableau).lastIndex
            return move(tableau, tableauTopIdx, foundation)
        }
        val (resolvedIndex, target) = resolveTapMove(pile, index) ?: return false
        return tapMove(pile, resolvedIndex, target)
    }

    /** Cycles through prioritized legal hints, or flags `noMoves` if none exist. */
    fun showHint() {
        val all = Engine.findHints(state)
        if (all.isEmpty()) {
            hint = null
            noMoves = true
            hintTrigger++
            return
        }
        val current = hint
        val idx = if (current != null) {
            val prevIdx = all.indexOf(current)
            if (prevIdx >= 0) (prevIdx + 1) % all.size else hintCycleIndex % all.size
        } else {
            hintCycleIndex % all.size
        }
        hint = all[idx]
        hintCycleIndex = (idx + 1) % all.size
        noMoves = false
        hintTrigger++
    }

    /** Clears any currently displayed hint or no-moves indicator. */
    fun clearHint() {
        hint = null
        noMoves = false
    }

    /** True when the current board can be safely auto-completed to victory. */
    val canAutoComplete: Boolean get() = !isBusyWithAutomation && autoCompletable

    private fun refreshAutoCompletable() {
        autoCompletable = Engine.canAutoComplete(state)
    }

    /**
     * Runs the omniscient solver on a background coroutine (up to `interactiveMaxDurationMs`)
     * to check whether the current board configuration is still winnable.
     */
    fun runSolverCheck() {
        if (isBusyWithAutomation || state.isWon || solverDialogState is SolverDialogState.Checking) return
        clearHintState()
        backgroundCacheJob?.cancel()
        backgroundCacheJob = null
        val snapshot = state
        val historySnapshot = undoHistory.toList()
        val solverConfig = DefaultGameConfig.solver
        solverDialogState = SolverDialogState.Checking
        solverSearchJob?.cancel()
        solverSearchJob = viewModelScope.launch {
            val activeJob = coroutineContext[Job]
            val startMs = System.currentTimeMillis()
            try {
                val nextDialogState = withContext(Dispatchers.Default) {
                    val result = Engine.solveOmniscient(
                        initial = snapshot,
                        maxStates = solverConfig.interactiveMaxStates,
                        maxDurationMs = solverConfig.interactiveMaxDurationMs,
                        isCancelled = { !isActive },
                    )
                    if (!isActive) return@withContext null
                    val snapshotHash = Engine.safeBoardHash(snapshot)
                    if (result.isSolvable) {
                        cacheSolvability(snapshotHash, true)
                        SolverDialogState.Solvable(
                            winningMoves = result.winningMoves,
                            exploredStates = result.exploredStates,
                        )
                    } else {
                        if (SolitaireSolver.hasStructuralDeadlock(snapshot)) {
                            cacheSolvability(snapshotHash, false)
                        }
                        val lastSolvablePoint = if (historySnapshot.isNotEmpty()) {
                            Engine.findLastSolvablePoint(
                                history = historySnapshot,
                                currentState = snapshot,
                                maxStatesPerCheck = solverConfig.binarySearchMaxStates,
                                maxDurationPerCheckMs = solverConfig.binarySearchMaxDurationMs,
                                knownSolvability = solvabilityCache,
                                isCancelled = { !isActive },
                            )
                        } else {
                            null
                        }
                        if (!isActive) return@withContext null
                        SolverDialogState.Unsolvable(
                            exploredStates = result.exploredStates,
                            lastSolvablePoint = lastSolvablePoint,
                        )
                    }
                } ?: return@launch
                val elapsedMs = System.currentTimeMillis() - startMs
                val remainingMinMs = solverConfig.interactiveMinDisplayMs - elapsedMs
                if (remainingMinMs > 0L) delay(remainingMinMs)
                if (solverSearchJob === activeJob && state === snapshot) {
                    solverDialogState = nextDialogState
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.e(SOLVER_LOG_TAG, "Solver check failed", e)
                if (solverSearchJob === activeJob) {
                    solverDialogState = SolverDialogState.Unsolvable(exploredStates = 0)
                }
            } finally {
                if (solverSearchJob === activeJob) {
                    solverSearchJob = null
                    if (solverDialogState is SolverDialogState.Checking) {
                        solverDialogState = null
                    }
                }
            }
        }
    }

    /**
     * Rewinds the game to the last solvable state without recording a loss, highlights and
     * animates the move that made the board unsolvable, and animates it returning to the solvable board.
     */
    fun returnToLastSolvablePoint() {
        val unsolvable = solverDialogState as? SolverDialogState.Unsolvable ?: return
        val point = unsolvable.lastSolvablePoint ?: return
        solverDialogState = null
        if (isBusyWithAutomation || state.isWon) return

        repeat(point.movesToUndo) {
            val prev = undoHistory.undo(state) ?: return@repeat
            state = prev
        }
        tapCycleTracker.clear()
        clearHintState()
        canUndo = undoHistory.canUndo
        canRedo = undoHistory.canRedo
        refreshAutoCompletable()
        save()

        val restoredSolvableState = state
        val moveLabel = Engine.formatMoveLabel(point.solvableState, point.fatalMove)
        solverPlaying = true
        solverCurrentStep = 1
        solverTotalSteps = 1
        lastSolverMove = null
        lastSolverReverseMove = null
        solverPlaybackJob?.cancel()
        solverPlaybackJob = viewModelScope.launch {
            val activeJob = coroutineContext[Job]
            try {
                if (point.fatalMove is SolverMove.Move) {
                    hint = Hint(point.fatalMove.from, point.fatalMove.index, point.fatalMove.to)
                }
                delay(DefaultUiConfig.animation.fatalMoveLeadInDelayMs)

                hint = null
                lastSolverReverseMove = null
                lastSolverMove = point.fatalMove
                state = point.unsolvableState
                debugBanner = "Unsolvable move ($moveLabel) — returned to last solvable point"
                delay(DefaultUiConfig.animation.fatalMoveHoldDelayMs)

                lastSolverMove = null
                lastSolverReverseMove = point.fatalMove
                state = restoredSolvableState
                delay(DefaultUiConfig.animation.solverFlightDurationMs.toLong())
            } finally {
                if (state === point.unsolvableState) {
                    state = restoredSolvableState
                    refreshAutoCompletable()
                    save()
                }
                if (solverPlaybackJob === activeJob) {
                    solverPlaybackJob = null
                    hint = null
                    solverPlaying = false
                    lastSolverMove = null
                    lastSolverReverseMove = null
                    refreshAutoCompletable()
                    save()
                }
            }
        }
    }

    /** Cancels any active solver search and closes the solver dialog. */
    fun dismissSolverDialog() {
        solverSearchJob?.cancel()
        solverSearchJob = null
        solverDialogState = null
    }

    /**
     * Highlights the first move of the solver's winning sequence on the board without forfeiting
     * the game or ending the player's win streak.
     */
    fun showOneWinningMove() {
        val solvable = solverDialogState as? SolverDialogState.Solvable ?: return
        val firstMove = solvable.winningMoves.firstOrNull() ?: return
        solverDialogState = null
        val moveLabel = Engine.formatMoveLabel(state, firstMove)
        hint = when (firstMove) {
            SolverMove.Draw -> Hint(Pile.Stock, 0, Pile.Waste)
            is SolverMove.Move -> Hint(firstMove.from, firstMove.index, firstMove.to)
        }
        noMoves = false
        hintTrigger++
        debugBanner = "Solver tip: $moveLabel"
    }

    /**
     * Records the current deal as a loss and automatically plays out the solver's winning
     * move sequence step by step on the board.
     */
    fun watchSolverSolution() {
        val solvable = solverDialogState as? SolverDialogState.Solvable ?: return
        val moves = solvable.winningMoves
        solverDialogState = null
        if (moves.isEmpty() || isBusyWithAutomation || state.isWon) return

        if (!dealForfeitedToSolver) {
            dealForfeitedToSolver = true
            stats = stats.recordLoss()
            store.saveStats(stats)
        }

        solverPlaybackMoves = moves
        solverPlaying = true
        solverPaused = false
        solverCurrentStep = 0
        solverTotalSteps = moves.size
        lastSolverMove = null
        lastSolverReverseMove = null
        launchSolverPlaybackLoop()
    }

    private fun launchSolverPlaybackLoop() {
        solverPlaybackJob?.cancel()
        solverPlaybackJob = viewModelScope.launch {
            val activeJob = coroutineContext[Job]
            try {
                while (solverCurrentStep < solverPlaybackMoves.size && !solverPaused && !state.isWon) {
                    val step = solverPlaybackMoves[solverCurrentStep]
                    val next = when (step) {
                        SolverMove.Draw -> Engine.draw(state)
                        is SolverMove.Move -> Engine.move(state, step.from, step.index, step.to)
                    } ?: break
                    solverCurrentStep++
                    lastSolverReverseMove = null
                    lastSolverMove = step
                    commit(next)
                    if (next.isWon) break
                    val baseDelayMs = if (next.areAllTableauCardsFaceUp) {
                        DefaultUiConfig.animation.autoCompleteStepDelayMs
                    } else {
                        DefaultUiConfig.animation.solverStepDelayMs
                    }
                    val stepDelayMs = if (solverFastSpeed) (baseDelayMs / 2L).coerceAtLeast(80L) else baseDelayMs
                    delay(stepDelayMs)
                }
            } finally {
                if (solverPlaybackJob === activeJob) {
                    solverPlaybackJob = null
                    if (!solverPaused || state.isWon || solverCurrentStep >= solverPlaybackMoves.size) {
                        solverPlaying = false
                        solverPaused = false
                        solverPlaybackMoves = emptyList()
                        lastSolverMove = null
                        lastSolverReverseMove = null
                        refreshAutoCompletable()
                        refreshDeadEndIndicator()
                        save()
                    }
                }
            }
        }
    }

    /** Toggles pause/resume during interactive solver playback. */
    fun toggleSolverPause() {
        if (!solverPlaying || solverPlaybackMoves.isEmpty()) return
        if (solverPaused) {
            solverPaused = false
            launchSolverPlaybackLoop()
        } else {
            solverPaused = true
            solverPlaybackJob?.cancel()
            solverPlaybackJob = null
        }
    }

    /** Toggles between 1x and 2x speed during solver playback. */
    fun toggleSolverSpeed() {
        solverFastSpeed = !solverFastSpeed
    }

    /** Steps forward one move in the active solver playback sequence. */
    fun stepSolverForward() {
        if (!solverPlaying || solverCurrentStep >= solverPlaybackMoves.size || state.isWon) return
        if (!solverPaused) {
            solverPaused = true
            solverPlaybackJob?.cancel()
            solverPlaybackJob = null
        }
        val step = solverPlaybackMoves[solverCurrentStep]
        val next = when (step) {
            SolverMove.Draw -> Engine.draw(state)
            is SolverMove.Move -> Engine.move(state, step.from, step.index, step.to)
        } ?: return
        solverCurrentStep++
        lastSolverReverseMove = null
        lastSolverMove = step
        commit(next)
        if (next.isWon) {
            stopSolverPlayback()
        }
    }

    /** Steps backward one move in the active solver playback sequence. */
    fun stepSolverBack() {
        if (!solverPlaying || solverCurrentStep <= 0 || state.isWon) return
        if (!solverPaused) {
            solverPaused = true
            solverPlaybackJob?.cancel()
            solverPlaybackJob = null
        }
        val prev = undoHistory.undo(state) ?: return
        val reversedStep = solverPlaybackMoves[solverCurrentStep - 1]
        solverCurrentStep--
        lastSolverMove = null
        lastSolverReverseMove = reversedStep
        state = prev
        canUndo = undoHistory.canUndo
        canRedo = undoHistory.canRedo
        refreshAutoCompletable()
    }

    /** Stops an in-progress step-by-step solver playback. */
    fun stopSolverPlayback() {
        solverPlaybackJob?.cancel()
        solverPlaybackJob = null
        hint = null
        solverPlaying = false
        solverPaused = false
        solverPlaybackMoves = emptyList()
        lastSolverMove = null
        lastSolverReverseMove = null
        refreshAutoCompletable()
        refreshDeadEndIndicator()
        save()
    }

    /** Animated step-by-step auto-completion of a guaranteed winning board, maximizing score. */
    fun autoComplete() {
        if (!canAutoComplete) return
        backgroundCacheJob?.cancel()
        backgroundCacheJob = null
        autoCompleting = true
        autoJob?.cancel()
        autoJob = viewModelScope.launch {
            val activeJob = coroutineContext[Job]
            var stuck = false
            try {
                val plannedMoves = Engine.planAutoComplete(state)
                if (plannedMoves != null) {
                    for (step in plannedMoves) {
                        if (state.isWon) break
                        val next = when (step) {
                            SolverMove.Draw -> Engine.draw(state, applyPenalty = false)
                            is SolverMove.Move -> Engine.move(state, step.from, step.index, step.to)
                        }
                        if (next == null) {
                            stuck = true
                            break
                        }
                        commit(next)
                        if (next.isWon) break
                        delay(DefaultUiConfig.animation.autoCompleteStepDelayMs)
                    }
                } else {
                    var found = state.foundationCardCount
                    var stalled = 0
                    while (!state.isWon) {
                        val next = Engine.autoCompleteStep(state)
                        if (next == null) {
                            stuck = true
                            break
                        }
                        commit(next)
                        if (next.isWon) break
                        val f = next.foundationCardCount
                        if (f > found) {
                            found = f
                            stalled = 0
                        } else if (++stalled > Engine.autoCompleteStallLimit(next)) {
                            stuck = true
                            break
                        }
                        delay(DefaultUiConfig.animation.autoCompleteStepDelayMs)
                    }
                }
            } finally {
                if (autoJob === activeJob) {
                    autoJob = null
                    autoCompleting = false
                    refreshAutoCompletable()
                    save()
                    if (!stuck && !state.isWon) maybeAutoComplete()
                }
            }
        }
    }

    /** Persists updated user [Settings] and applies debug/auto-complete changes immediately. */
    fun updateSettings(s: Settings) {
        settings = s
        Engine.debugMode = s.debugMode
        if (!s.debugMode) debugBanner = null
        if (!s.solverEnabled) {
            backgroundCacheJob?.cancel()
            dismissSolverDialog()
            if (solverPlaying) stopSolverPlayback()
        }
        refreshDeadEndIndicator()
        store.saveSettings(s)
        if (!solverPlaying) maybeAutoComplete()
    }

    private companion object {
        const val SOLVER_LOG_TAG = "SolitaireSolver"
        const val BACKGROUND_PROBE_DEBOUNCE_MS = 350L
        const val MAX_SOLVABILITY_CACHE_SIZE = 2_048
    }
}
