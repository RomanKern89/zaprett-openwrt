package io.github.romankern89.zaprett.check

import io.github.romankern89.zaprett.engine.Strategy

/**
 * Ranking of strategies after the probe. Pure logic, covered by unit tests.
 *
 * 1. Most targets opened wins.
 * 2. Among those, every strategy within [TIE_RATIO] of the fastest average (or [TIE_MS]) counts as a tie:
 *    timings on a phone jitter far more than that, so "fastest" alone would pick at random.
 * 3. In a tie the current strategy is kept (no pointless switch); otherwise the earliest one in the list wins —
 *    the list goes from general-purpose to special-case strategies.
 */
object AutoPick {
    data class Scored(val strategy: Strategy, val result: ProbeResult)

    const val TIE_RATIO = 1.25
    const val TIE_MS = 150L

    fun best(results: List<Scored>, baseline: ProbeResult?, currentId: String? = null): Scored? {
        val candidates = results.filter { it.result.total > 0 && it.result.ok > 0 }
        if (candidates.isEmpty()) return null
        val maxOk = candidates.maxOf { it.result.ok }
        // A strategy is only worth choosing when it opens at least as much as the network does without it.
        if (baseline != null && maxOk < baseline.ok) return null
        val top = candidates.filter { it.result.ok == maxOk }
        val fastest = top.minOf { it.result.avgMs }
        val limit = maxOf((fastest * TIE_RATIO).toLong(), fastest + TIE_MS)
        val tie = top.filter { it.result.avgMs <= limit }
        return tie.firstOrNull { it.strategy.id == currentId } ?: tie.minBy { s -> results.indexOfFirst { it.strategy.id == s.strategy.id } }
    }

    /** True when every target already opens without the bypass: there is nothing to work around here. */
    fun noBlocking(baseline: ProbeResult?): Boolean = baseline != null && baseline.total > 0 && baseline.ok == baseline.total
}
