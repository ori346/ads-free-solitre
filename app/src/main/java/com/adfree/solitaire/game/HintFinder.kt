package com.adfree.solitaire.game

/**
 * Computes prioritized player hints aligned with tap-to-move heuristics and checks whether
 * cycling the stock can yield a playable card.
 *
 * Priority order:
 * 1. Moves to Foundation (lowest rank first, preferring moves that also uncover hidden/foundation cards).
 * 2. Tableau moves that reveal a face-down card.
 * 3. Tableau moves that free an immediate foundation card, break a non-descending pair, or empty a column for a King.
 * 4. Waste-to-Tableau moves.
 * 5. Productive Foundation-to-Tableau moves that unlock a hidden card, free a foundation card, or unblock waste.
 * 6. Drawing/recycling from Stock when the cycle yields a playable card.
 * 7. Non-improving legal tableau moves (e.g., lateral parent swaps or emptying a column with no King waiting) last.
 */
object HintFinder {
    private data class FoundationCandidate(val hint: Hint, val rank: Int, val bonusPriority: Int)
    private data class ScoredHint(val hint: Hint, val hiddenCount: Int, val targetScore: Int)

    /** Returns all distinct suggested hints in [s], ordered from highest to lowest priority. */
    fun findHints(s: GameState): List<Hint> {
        val hints = mutableListOf<Hint>()
        val seenSources = HashSet<Pair<Pile, Int>>()

        fun addHint(h: Hint) {
            if (seenSources.add(h.from to h.index)) {
                hints.add(h)
            }
        }

        val sources = collectFaceUpSources(s)
        val hasWaitingKing = hasKingWaitingForEmptyColumn(s)

        addFoundationHints(s, sources, ::addHint)
        addRevealTableauHints(s, sources, ::addHint)
        addStructuralProgressTableauHints(s, sources, hasWaitingKing, ::addHint)
        addWasteToTableauHint(s, ::addHint)
        addFoundationToTableauHints(s, ::addHint)

        if (canStockCycleProduceMove(s)) {
            addHint(Hint(Pile.Stock, 0, Pile.Waste))
        }

        addNonProgressTableauHints(s, sources, hasWaitingKing, ::addHint)
        return hints
    }

    /** Returns the highest-priority hint for [s], or `null` if no moves remain. */
    fun findHint(s: GameState): Hint? = findHints(s).firstOrNull()

    /** True if drawing/recycling through the stock and waste cycle can expose a playable waste card. */
    fun canStockCycleProduceMove(s: GameState): Boolean =
        GameRules.stockWasteCycleStates(s)
            .drop(1)
            .any { (_, next) ->
                next.waste.isNotEmpty() && GameRules.canMoveToAnyTarget(next, Pile.Waste, next.waste.lastIndex)
            }

    private fun collectFaceUpSources(s: GameState): List<Pair<Pile, Int>> = buildList {
        if (s.waste.isNotEmpty()) add(Pile.Waste to s.waste.lastIndex)
        for (t in GameRules.allTableaus) {
            val col = s.pile(t)
            for (i in col.indices) {
                if (col[i].faceUp) add(t to i)
            }
        }
    }

    private fun hasKingWaitingForEmptyColumn(s: GameState): Boolean {
        val kingOverHidden = GameRules.allTableaus.any { t ->
            val col = s.pile(t)
            val firstUp = col.indexOfFirst { it.faceUp }
            firstUp > 0 && col[firstUp].isKing
        }
        if (kingOverHidden) return true
        return s.waste.any { it.isKing } || s.stock.any { it.isKing }
    }

    private inline fun addFoundationHints(
        s: GameState,
        sources: List<Pair<Pile, Int>>,
        emit: (Hint) -> Unit,
    ) {
        val candidates = mutableListOf<FoundationCandidate>()
        for ((pile, index) in sources) {
            val src = s.pile(pile)
            if (index != src.lastIndex) continue
            val target = GameRules.allFoundations.firstOrNull { GameRules.canMove(s, pile, index, it) } ?: continue
            val card = src[index]
            val uncoversHidden = pile is Pile.Tableau && index > 0 && !src[index - 1].faceUp
            val uncoversFoundation = pile is Pile.Tableau &&
                index > 0 &&
                src[index - 1].faceUp &&
                GameRules.canMoveCardToAnyFoundation(s, src[index - 1])
            val bonus = when {
                uncoversHidden -> 2
                uncoversFoundation -> 1
                else -> 0
            }
            candidates.add(FoundationCandidate(Hint(pile, index, target), card.rank, bonus))
        }
        candidates
            .sortedWith(compareBy<FoundationCandidate> { it.rank }.thenByDescending { it.bonusPriority })
            .forEach { emit(it.hint) }
    }

    private inline fun addRevealTableauHints(
        s: GameState,
        sources: List<Pair<Pile, Int>>,
        emit: (Hint) -> Unit,
    ) {
        val candidates = mutableListOf<ScoredHint>()
        for ((pile, index) in sources) {
            if (pile !is Pile.Tableau || index <= 0) continue
            val src = s.pile(pile)
            if (src[index - 1].faceUp) continue
            val bestTarget = GameRules.allTableaus
                .filter { GameRules.canMove(s, pile, index, it) }
                .maxByOrNull { TapTargetScorer.scoreTableauTarget(s, pile, index, it) }
                ?: continue
            candidates.add(
                ScoredHint(
                    hint = Hint(pile, index, bestTarget),
                    hiddenCount = index,
                    targetScore = TapTargetScorer.scoreTableauTarget(s, pile, index, bestTarget),
                ),
            )
        }
        candidates
            .sortedWith(compareByDescending<ScoredHint> { it.targetScore }.thenByDescending { it.hiddenCount })
            .forEach { emit(it.hint) }
    }

    private inline fun addStructuralProgressTableauHints(
        s: GameState,
        sources: List<Pair<Pile, Int>>,
        hasWaitingKing: Boolean,
        emit: (Hint) -> Unit,
    ) {
        val candidates = mutableListOf<Pair<Hint, Int>>()
        for ((pile, index) in sources) {
            if (pile !is Pile.Tableau) continue
            val src = s.pile(pile)
            val isReveal = index > 0 && !src[index - 1].faceUp
            if (isReveal) continue

            val isEmptyingForKing = index == 0 && hasWaitingKing
            val isUsefulSplit = index > 0 &&
                src[index - 1].faceUp &&
                (
                    !GameRules.isValidRun(listOf(src[index - 1], src[index])) ||
                        GameRules.canMoveCardToAnyFoundation(s, src[index - 1])
                    )
            if (!isEmptyingForKing && !isUsefulSplit) continue

            val bestTarget = GameRules.allTableaus
                .filter { t ->
                    GameRules.canMove(s, pile, index, t) &&
                        !(index == 0 && s.pile(t).isEmpty())
                }
                .maxByOrNull { TapTargetScorer.scoreTableauTarget(s, pile, index, it) }
                ?: continue
            candidates.add(Hint(pile, index, bestTarget) to TapTargetScorer.scoreTableauTarget(s, pile, index, bestTarget))
        }
        candidates.sortedByDescending { it.second }.forEach { emit(it.first) }
    }

    private inline fun addWasteToTableauHint(s: GameState, emit: (Hint) -> Unit) {
        if (s.waste.isEmpty()) return
        val wasteTopIdx = s.waste.lastIndex
        GameRules.allTableaus
            .filter { GameRules.canMove(s, Pile.Waste, wasteTopIdx, it) }
            .maxByOrNull { TapTargetScorer.scoreTableauTarget(s, Pile.Waste, wasteTopIdx, it) }
            ?.let { emit(Hint(Pile.Waste, wasteTopIdx, it)) }
    }

    private inline fun addFoundationToTableauHints(s: GameState, emit: (Hint) -> Unit) {
        val candidates = mutableListOf<Pair<Hint, Int>>()
        for (f in GameRules.allFoundations) {
            val fPile = s.pile(f)
            if (fPile.isEmpty()) continue
            val fIdx = fPile.lastIndex
            val card = fPile[fIdx]
            if (card.rank < Card.RANK_THREE) continue
            if (hasSameColorPartnerExposedOnTableau(s, card)) continue

            val validTargets = GameRules.allTableaus
                .filter { to ->
                    GameRules.canMove(s, f, fIdx, to) &&
                        foundationPullMakesSense(s, card, to)
                }
            val bestTarget = validTargets.maxByOrNull {
                TapTargetScorer.scoreTableauTarget(s, f, fIdx, it)
            } ?: continue
            candidates.add(Hint(f, fIdx, bestTarget) to TapTargetScorer.scoreTableauTarget(s, f, fIdx, bestTarget))
        }
        candidates.sortedByDescending { it.second }.forEach { emit(it.first) }
    }

    private fun hasSameColorPartnerExposedOnTableau(s: GameState, card: Card): Boolean =
        s.tableau.any { col ->
            val top = col.lastOrNull() ?: return@any false
            top.faceUp && top.suit != card.suit && top.suit.isRed == card.suit.isRed && top.rank == card.rank
        }

    private fun foundationPullMakesSense(s: GameState, card: Card, dest: Pile.Tableau): Boolean {
        val childRank = card.rank - 1
        // 1. Enables moving a tableau stack to reveal a hidden card or free an immediate foundation card.
        for (t in GameRules.allTableaus) {
            if (t == dest) continue
            val col = s.pile(t)
            for (idx in 1 until col.size) {
                val c = col[idx]
                if (!c.faceUp || c.rank != childRank || !c.hasOppositeColor(card)) continue
                val beneath = col[idx - 1]
                val enablesProgress = !beneath.faceUp || GameRules.canMoveCardToAnyFoundation(s, beneath)
                if (enablesProgress && !GameRules.canMoveToAnyTarget(s, t, idx)) {
                    return true
                }
            }
        }
        // 2. Enables playing a stuck waste top card that uncovers a playable waste card or unlocks a hidden pivot.
        if (s.waste.isNotEmpty()) {
            val wIdx = s.waste.lastIndex
            val w = s.waste[wIdx]
            if (w.rank == childRank && w.hasOppositeColor(card) && !GameRules.canMoveToAnyTarget(s, Pile.Waste, wIdx)) {
                val uncoversPlayableWaste = wIdx > 0 &&
                    GameRules.canMoveToAnyTarget(s.withPile(Pile.Waste, s.waste.dropLast(1)), Pile.Waste, wIdx - 1)
                val unlocksHiddenPivot = w.rank > Card.RANK_ACE &&
                    s.tableau.any { col ->
                        val firstUp = col.indexOfFirst { it.faceUp }
                        firstUp > 0 && col[firstUp].rank == w.rank - 1 && col[firstUp].hasOppositeColor(w)
                    }
                if (uncoversPlayableWaste || unlocksHiddenPivot) return true
            }
        }
        return false
    }

    private inline fun addNonProgressTableauHints(
        s: GameState,
        sources: List<Pair<Pile, Int>>,
        hasWaitingKing: Boolean,
        emit: (Hint) -> Unit,
    ) {
        val candidates = mutableListOf<Pair<Hint, Int>>()
        for ((pile, index) in sources) {
            if (pile !is Pile.Tableau) continue
            val src = s.pile(pile)
            if (index == 0) {
                if (hasWaitingKing) continue
                val bestTarget = GameRules.allTableaus
                    .filter { t -> GameRules.canMove(s, pile, 0, t) && s.pile(t).isNotEmpty() }
                    .maxByOrNull { TapTargetScorer.scoreTableauTarget(s, pile, 0, it) }
                    ?: continue
                candidates.add(Hint(pile, 0, bestTarget) to TapTargetScorer.scoreTableauTarget(s, pile, 0, bestTarget))
                continue
            }
            val prev = src[index - 1]
            if (!prev.faceUp) continue
            val bestTarget = GameRules.allTableaus
                .filter { t ->
                    GameRules.canMove(s, pile, index, t) &&
                        s.pile(t).isNotEmpty() &&
                        s.pile(t).last().id != prev.id
                }
                .maxByOrNull { TapTargetScorer.scoreTableauTarget(s, pile, index, it) }
                ?: continue
            candidates.add(Hint(pile, index, bestTarget) to TapTargetScorer.scoreTableauTarget(s, pile, index, bestTarget))
        }
        candidates.sortedByDescending { it.second }.forEach { emit(it.first) }
    }
}
