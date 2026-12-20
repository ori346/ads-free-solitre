package com.adfree.solitaire.game

import com.adfree.solitaire.config.DefaultGameConfig
import com.adfree.solitaire.config.GameConfig
import java.security.SecureRandom
import java.time.LocalDate
import java.util.Locale
import kotlin.random.Random
import kotlin.random.asKotlinRandom

/**
 * Deals standard 52-card Klondike layouts and optionally filters deals for omniscient solvability.
 */
object GameDealer {
    private const val DEAL_CODE_LENGTH = 6
    private const val DEAL_CODE_RADIX = 36
    private const val DEAL_SEED_SPACE = 2_176_782_336L // 36^6
    private const val DAILY_SEED_SALT = 0x5011_7A1EL
    private const val DAILY_SEED_MULT = 6_364_136_223_846_793_005L

    private val secureRandom: Random = SecureRandom().asKotlinRandom()

    /** Generates a fresh random deal seed in `[0, 36^6)` suitable for a 6-character deal code. */
    fun randomDealSeed(random: Random = secureRandom): Long = random.nextLong(DEAL_SEED_SPACE)

    /** Encodes a numeric [seed] as a deterministic 6-character uppercase base-36 deal code. */
    fun encodeDealCode(seed: Long): String {
        val normalized = ((seed % DEAL_SEED_SPACE) + DEAL_SEED_SPACE) % DEAL_SEED_SPACE
        return normalized.toString(DEAL_CODE_RADIX).uppercase(Locale.US).padStart(DEAL_CODE_LENGTH, '0')
    }

    /** Parses a user-entered deal code (up to 6 alphanumeric base-36 characters) into a numeric seed, or `null`. */
    fun decodeDealCode(code: String): Long? {
        val cleaned = code.trim().uppercase(Locale.US)
        if (cleaned.isEmpty() || cleaned.length > DEAL_CODE_LENGTH) return null
        if (!cleaned.all { it in '0'..'9' || it in 'A'..'Z' }) return null
        return cleaned.toLongOrNull(DEAL_CODE_RADIX)?.let { it % DEAL_SEED_SPACE }
    }

    /** Derives a deterministic offline Daily Challenge seed from the calendar [date] and [drawCount]. */
    fun dailyChallengeSeed(date: LocalDate = LocalDate.now(), drawCount: Int = 1): Long {
        val dayKey = date.year * 10_000L + date.monthValue * 100L + date.dayOfMonth
        val mixed = (dayKey xor (drawCount.toLong() shl 20) xor DAILY_SEED_SALT) * DAILY_SEED_MULT
        return ((mixed % DEAL_SEED_SPACE) + DEAL_SEED_SPACE) % DEAL_SEED_SPACE
    }

    /** Deals a raw shuffled 52-card Klondike [GameState] using [random] and [config]. */
    fun dealRawGame(
        drawCount: Int,
        random: Random = secureRandom,
        config: GameConfig = DefaultGameConfig,
    ): GameState {
        val deck = Card.standardDeck(ranksPerSuit = config.rules.ranksPerSuit).shuffled(random)
        var idx = 0
        val tab = (0 until config.rules.tableauColumnCount).map { col ->
            (0..col).map { row -> deck[idx++].copy(faceUp = row == col) }
        }
        return GameState(
            stock = deck.drop(idx),
            waste = emptyList(),
            foundations = List(config.rules.suitsCount) { emptyList() },
            tableau = tab,
            drawCount = drawCount,
        )
    }

    /**
     * Deals a new game, redrawing up to `config.rules.maxSolvableDealAttempts` times until
     * [SolitaireSolver.isSolvableOmniscient] succeeds when [ensureSolvable] is enabled.
     */
    fun newGame(
        drawCount: Int,
        random: Random = secureRandom,
        ensureSolvable: Boolean = true,
        debug: Boolean = false,
        config: GameConfig = DefaultGameConfig,
        onUnsolvableDeal: ((attempt: Int, state: GameState) -> Unit)? = null,
    ): GameState {
        var attempts = 0
        while (true) {
            attempts++
            val candidate = dealRawGame(drawCount, random, config)
            if (!ensureSolvable || SolitaireSolver.isSolvableOmniscient(candidate, config.solver.defaultMaxStates)) {
                if (debug && attempts > 1) {
                    println("[Solitaire Debug] Selected solvable deal on attempt #$attempts (drawCount=$drawCount)")
                }
                return candidate
            }
            if (debug) {
                val topTableau = candidate.tableau.mapIndexed { i, col ->
                    val c = col.last()
                    "Col${i + 1}:${c.rankLabel}${c.suit.name.first()}"
                }.joinToString(" ")
                println("[Solitaire Debug] Unsolvable deal drawn on attempt #$attempts (drawCount=$drawCount, $topTableau) - redrawing...")
            }
            onUnsolvableDeal?.invoke(attempts, candidate)
            if (attempts >= config.rules.maxSolvableDealAttempts) return candidate
        }
    }

    /** Deterministic seeded overload for dealing a new game. */
    fun newGame(
        drawCount: Int,
        seed: Long,
        ensureSolvable: Boolean = true,
        debug: Boolean = false,
        config: GameConfig = DefaultGameConfig,
    ): GameState = newGame(
        drawCount = drawCount,
        random = Random(seed),
        ensureSolvable = ensureSolvable,
        debug = debug,
        config = config,
    )
}
