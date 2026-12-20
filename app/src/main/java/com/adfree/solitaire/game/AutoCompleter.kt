package com.adfree.solitaire.game

import com.adfree.solitaire.config.DefaultGameConfig
import com.adfree.solitaire.config.SolverConfig

/**
 * Deterministic auto-completion checker and step executor once all tableau cards are face-up.
 */
object AutoCompleter {
    /**
     * True when the game is not yet won, every tableau card is face-up, and simulating
     * auto-completion to victory succeeds cleanly in the current draw mode.
     */
    fun canAutoComplete(s: GameState): Boolean {
        if (s.isWon || !s.areAllTableauCardsFaceUp) return false
        return simulateAutoComplete(s) != null
    }

    /**
     * Maximum consecutive auto-complete steps without foundation progress before aborting.
     * Sized to exceed a full stock/waste cycle plus interleaved tableau-splitting moves.
     */
    fun autoCompleteStallLimit(
        s: GameState,
        config: SolverConfig = DefaultGameConfig.solver,
    ): Int = config.autoCompleteStallMultiplier * (s.stock.size + s.waste.size) + config.autoCompleteStallBaseMargin

    /** Runs auto-complete to completion and returns the won [GameState], or `null` if it stalls. */
    fun simulateAutoComplete(
        s: GameState,
        config: SolverConfig = DefaultGameConfig.solver,
    ): GameState? = simulateAutoCompleteWithMoves(s, config, optimizeForScore = true)?.first

    private enum class WasteParkPolicy {
        OPTIMAL_SCORE,
        NONE,
        UNCOVER_FOUNDATION,
        WHEN_PREDECESSOR_IN_DECK,
        ALWAYS,
    }

    /**
     * Runs auto-complete to completion and returns `(wonState, executedMoves)`, or `null` if it stalls.
     * When [optimizeForScore] is `true`, selects the winning sequence with the highest final score
     * (breaking ties by fewest moves); otherwise selects the shortest winning sequence.
     */
    fun simulateAutoCompleteWithMoves(
        s: GameState,
        config: SolverConfig = DefaultGameConfig.solver,
        optimizeForScore: Boolean = false,
    ): Pair<GameState, List<SolverMove>>? {
        val candidates = WasteParkPolicy.entries.mapNotNull { policy -> runSimulation(s, config, policy) }
        return if (optimizeForScore) {
            candidates.maxWithOrNull(
                compareBy<Pair<GameState, List<SolverMove>>> { it.first.score }
                    .thenByDescending { -it.second.size },
            )
        } else {
            candidates.minByOrNull { it.second.size }
        }
    }

    private fun runSimulation(
        s: GameState,
        config: SolverConfig,
        policy: WasteParkPolicy,
    ): Pair<GameState, List<SolverMove>>? {
        var curr = s
        var found = curr.foundationCardCount
        var stalled = 0
        val moves = mutableListOf<SolverMove>()
        while (!curr.isWon) {
            val (move, next) = autoCompleteStepWithMove(curr, policy) ?: return null
            moves.add(move)
            curr = next
            val f = curr.foundationCardCount
            if (f > found) {
                found = f
                stalled = 0
            } else if (++stalled > autoCompleteStallLimit(curr, config)) {
                return null
            }
        }
        return curr to moves
    }

    /** Executes one auto-complete step, returning the resulting [GameState] or `null` if stuck. */
    fun autoCompleteStep(s: GameState): GameState? = autoCompleteStepWithMove(s)?.second

    /** Executes one auto-complete step and returns both the [SolverMove] taken and the next [GameState]. */
    fun autoCompleteStepWithMove(s: GameState): Pair<SolverMove, GameState>? =
        autoCompleteStepWithMove(s, WasteParkPolicy.OPTIMAL_SCORE)

    private fun autoCompleteStepWithMove(
        s: GameState,
        policy: WasteParkPolicy,
    ): Pair<SolverMove, GameState>? {
        if (policy == WasteParkPolicy.OPTIMAL_SCORE) {
            return optimalScoreStepWithMove(s)
        }
        // 1. Move the lowest-rank playable exposed card to a foundation (prefer Waste on rank ties).
        val topSources = GameRules.rankOrderedExposedSourcePiles(s)
        for (p in topSources) {
            val idx = s.pile(p).lastIndex
            for (f in GameRules.allFoundations) {
                GameRules.move(s, p, idx, f)?.let { return SolverMove.Move(p, idx, f) to it }
            }
        }

        // 2. Uncover a card stuck beneath a non-descending tableau boundary.
        findUncoverBoundaryMove(s)?.let { return it }

        // 3. Optionally park the top waste card onto a clean descending tableau column before drawing over it.
        if (shouldParkWasteCard(s, policy)) {
            val wIdx = s.waste.lastIndex
            for (dest in GameRules.allTableaus) {
                val destCol = s.pile(dest)
                if (destCol.isEmpty() || !GameRules.isValidRun(destCol)) continue
                GameRules.move(s, Pile.Waste, wIdx, dest)?.let {
                    return SolverMove.Move(Pile.Waste, wIdx, dest) to it
                }
            }
        }

        // 4. Draw or recycle stock/waste without penalty.
        if (s.stock.isNotEmpty() || s.waste.isNotEmpty()) {
            GameRules.draw(s, applyPenalty = false)?.let { return SolverMove.Draw to it }
        }
        return null
    }

    /**
     * Maximizes Klondike score during auto-complete by routing every reachable stock/waste card
     * through the tableau (+5 waste-to-tableau + 10 to-foundation = +15) rather than directly
     * from waste to foundation (+10), holding tableau parents while deck children still need them.
     */
    private fun optimalScoreStepWithMove(s: GameState): Pair<SolverMove, GameState>? {
        val deckCards = if (s.stock.isEmpty() && s.waste.isEmpty()) emptyList() else s.stock + s.waste
        val parkable = computeParkableDeckCards(s, deckCards)

        // 1. Park the top waste card onto a clean tableau column (+5 pts) whenever legal.
        findOptimalWasteParkMove(s, cleanOnly = true)?.let { return it }

        // 2. Promote the lowest-rank exposed card to foundation (+10 pts) unless it is still needed
        //    on tableau to earn +5 for a deck card, or is a parkable waste card.
        val topSources = GameRules.rankOrderedExposedSourcePiles(s)
        for (p in topSources) {
            val idx = s.pile(p).lastIndex
            val card = s.pile(p)[idx]
            if (p == Pile.Waste && parkable[card.id]) continue
            if (p is Pile.Tableau && isTableauParentNeededByDeck(s, p, card, deckCards, parkable)) continue
            for (f in GameRules.allFoundations) {
                GameRules.move(s, p, idx, f)?.let { return SolverMove.Move(p, idx, f) to it }
            }
        }

        // 3. Uncover a card stuck beneath a non-descending tableau boundary.
        findUncoverBoundaryMove(s)?.let { return it }

        // 4. If a King is waiting in stock/waste and no empty column exists yet, clear a non-King column.
        if (deckCards.any { it.isKing } && s.tableau.none { it.isEmpty() }) {
            for (from in GameRules.allTableaus) {
                val col = s.pile(from)
                if (col.isEmpty() || col[0].isKing || !GameRules.isValidRun(col)) continue
                for (dest in GameRules.allTableaus) {
                    if (dest == from || s.pile(dest).isEmpty()) continue
                    GameRules.move(s, from, 0, dest)?.let { return SolverMove.Move(from, 0, dest) to it }
                }
            }
        }

        // 5. Park top waste card onto any legal tableau column (even if non-clean).
        findOptimalWasteParkMove(s, cleanOnly = false)?.let { return it }

        // 6. Draw/recycle stock/waste without penalty if cycling can expose a parkable or unparkable playable card.
        if ((s.stock.isNotEmpty() || s.waste.isNotEmpty()) && canCycleParkOrPromoteUnparkable(s, parkable)) {
            GameRules.draw(s, applyPenalty = false)?.let { return SolverMove.Draw to it }
        }

        // 7. Fallback: break any holdback or Draw-3 parity stall.
        //    7a. Prefer promoting a Tableau card first (never forfeits a +5 waste-park bonus directly).
        for (p in topSources) {
            if (p !is Pile.Tableau) continue
            val idx = s.pile(p).lastIndex
            for (f in GameRules.allFoundations) {
                GameRules.move(s, p, idx, f)?.let { return SolverMove.Move(p, idx, f) to it }
            }
        }

        //    7b. Before promoting a parkable Waste card directly to Foundation (+10 instead of +15),
        //        cycle if a lower-rank playable Waste card is reachable in stock/waste so promoting
        //        it first can uncover a buried tableau parent for this card.
        if (s.waste.isNotEmpty() && (s.stock.isNotEmpty() || s.waste.size > 1)) {
            val currentWaste = s.waste.last()
            if (parkable[currentWaste.id] && hasLowerRankPlayableInCycle(s, currentWaste.rank)) {
                GameRules.draw(s, applyPenalty = false)?.let { return SolverMove.Draw to it }
            }
        }

        //    7c. Otherwise promote any remaining exposed card (Waste -> Foundation).
        for (p in topSources) {
            val idx = s.pile(p).lastIndex
            for (f in GameRules.allFoundations) {
                GameRules.move(s, p, idx, f)?.let { return SolverMove.Move(p, idx, f) to it }
            }
        }

        if (s.stock.isNotEmpty() || s.waste.isNotEmpty()) {
            GameRules.draw(s, applyPenalty = false)?.let { return SolverMove.Draw to it }
        }
        return null
    }

    private fun computeParkableDeckCards(s: GameState, deckCards: List<Card>): BooleanArray {
        val parkable = BooleanArray(Card.DECK_SIZE)
        if (deckCards.isEmpty()) return parkable
        val redAvailable = BooleanArray(Card.RANK_KING + 1)
        val blackAvailable = BooleanArray(Card.RANK_KING + 1)
        for (col in s.tableau) {
            for (c in col) {
                if (c.suit.isRed) redAvailable[c.rank] = true else blackAvailable[c.rank] = true
            }
        }
        for (rank in Card.RANK_KING downTo Card.RANK_ACE) {
            for (c in deckCards) {
                if (c.rank != rank) continue
                val oppAvailable = if (c.suit.isRed) blackAvailable else redAvailable
                val canPark = rank == Card.RANK_KING || oppAvailable[rank + 1]
                if (canPark) {
                    parkable[c.id] = true
                    if (c.suit.isRed) redAvailable[rank] = true else blackAvailable[rank] = true
                }
            }
        }
        return parkable
    }

    private fun isTableauParentNeededByDeck(
        s: GameState,
        sourcePile: Pile.Tableau,
        card: Card,
        deckCards: List<Card>,
        parkable: BooleanArray,
    ): Boolean {
        if (deckCards.isEmpty() || card.rank <= Card.RANK_ACE) return false
        val childRank = card.rank - 1
        val neededByDeckChild = deckCards.any { d ->
            parkable[d.id] && d.rank == childRank && d.hasOppositeColor(card)
        }
        if (!neededByDeckChild) return false
        val hasAlternateExposedParent = GameRules.allTableaus.any { t ->
            if (t == sourcePile) return@any false
            val top = s.pile(t).lastOrNull() ?: return@any false
            top.rank == card.rank && top.suit.isRed == card.suit.isRed
        }
        return !hasAlternateExposedParent
    }

    private fun findOptimalWasteParkMove(
        s: GameState,
        cleanOnly: Boolean,
    ): Pair<SolverMove, GameState>? {
        if (s.waste.isEmpty()) return null
        val wIdx = s.waste.lastIndex
        val wasteCard = s.waste[wIdx]
        val emptyCount = s.tableau.count { it.isEmpty() }
        val kingBoundaryNeedsEmpty = wasteCard.isKing && emptyCount == 1 && hasNonDescendingKingBoundary(s)
        val canPromoteNow = GameRules.canMoveCardToAnyFoundation(s, wasteCard)
        for (dest in GameRules.allTableaus) {
            val destCol = s.pile(dest)
            if (cleanOnly) {
                if (destCol.isEmpty() && kingBoundaryNeedsEmpty) continue
                if (destCol.isNotEmpty() && !GameRules.isValidRun(destCol)) continue
            } else if (!canPromoteNow && destCol.any { it.rank < wasteCard.rank }) {
                continue
            }
            GameRules.move(s, Pile.Waste, wIdx, dest)?.let {
                return SolverMove.Move(Pile.Waste, wIdx, dest) to it
            }
        }
        return null
    }

    private fun hasLowerRankPlayableInCycle(s: GameState, currentRank: Int): Boolean =
        GameRules.stockWasteCycleStates(s)
            .drop(1)
            .any { (_, next) ->
                val top = next.waste.lastOrNull() ?: return@any false
                top.rank < currentRank && GameRules.canMoveCardToAnyFoundation(next, top)
            }

    private fun hasNonDescendingKingBoundary(s: GameState): Boolean =
        s.tableau.any { col ->
            (1 until col.size).any { i -> col[i].isKing }
        }

    private fun canCycleParkOrPromoteUnparkable(s: GameState, parkable: BooleanArray): Boolean =
        GameRules.stockWasteCycleStates(s)
            .drop(1)
            .any { (_, next) ->
                if (next.waste.isEmpty()) return@any false
                val wIdx = next.waste.lastIndex
                val top = next.waste[wIdx]
                GameRules.allTableaus.any { GameRules.canMove(next, Pile.Waste, wIdx, it) } ||
                    (!parkable[top.id] && GameRules.canMoveCardToAnyFoundation(next, top))
            }

    private fun findUncoverBoundaryMove(s: GameState): Pair<SolverMove, GameState>? {
        for (t in GameRules.allTableaus) {
            val col = s.pile(t)
            for (i in col.indices) {
                if (i == 0) continue
                val prev = col[i - 1]
                val curr = col[i]
                val isDescendingPair = prev.rank == curr.rank + 1 && prev.hasOppositeColor(curr)
                if (!isDescendingPair) {
                    for (dest in GameRules.allTableaus) {
                        if (dest == t) continue
                        GameRules.move(s, t, i, dest)?.let { return SolverMove.Move(t, i, dest) to it }
                    }
                }
            }
        }
        return null
    }

    private fun shouldParkWasteCard(s: GameState, policy: WasteParkPolicy): Boolean {
        if (s.waste.isEmpty()) return false
        return when (policy) {
            WasteParkPolicy.OPTIMAL_SCORE -> true
            WasteParkPolicy.NONE -> false
            WasteParkPolicy.UNCOVER_FOUNDATION -> {
                s.waste.size >= 2 && GameRules.canMoveCardToAnyFoundation(s, s.waste[s.waste.lastIndex - 1])
            }
            WasteParkPolicy.WHEN_PREDECESSOR_IN_DECK -> {
                val top = s.waste.last()
                val uncoversFoundation =
                    s.waste.size >= 2 && GameRules.canMoveCardToAnyFoundation(s, s.waste[s.waste.lastIndex - 1])
                if (uncoversFoundation) return true
                if (s.stock.isEmpty() || top.rank <= Card.RANK_ACE) return false
                val neededId = Card(top.suit, top.rank - 1).id
                s.stock.any { it.id == neededId } || s.waste.any { it.id == neededId }
            }
            WasteParkPolicy.ALWAYS -> s.stock.isNotEmpty() || s.waste.size > 1
        }
    }
}
