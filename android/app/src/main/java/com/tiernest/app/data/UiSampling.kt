package com.tiernest.app.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

data class UiSamplingRequest(val active: Boolean, val refreshPeers: Boolean)

/** Lifecycle visibility alone can outlive a screen-off event. A paused core
 * also has nothing to sample; neither case should keep a UI timer running. */
fun uiSamplingRequests(visible: StateFlow<Boolean>, dataVisible: StateFlow<Boolean>,
                       peersVisible: StateFlow<Boolean>, interactive: StateFlow<Boolean>,
                       coreActive: StateFlow<Boolean>): Flow<UiSamplingRequest> =
    combine(visible, dataVisible, peersVisible, interactive, coreActive) { ui, data, peers, screen, core ->
        val active = ui && data && screen && core
        UiSamplingRequest(active, active && peers)
    }.distinctUntilChanged()

/** Counters also arrive from network events and route maintenance. Treat them
 * as part of the same three-second series, including during fast tab changes. */
class UiTraffic {
    private var lastAt = -1L
    private var received = 0L
    private var sent = 0L
    var samples: List<Pair<Float, Float>> = emptyList()
        private set

    fun reset() {
        lastAt = -1L
        samples = emptyList()
    }

    fun remaining(now: Long): Long =
        if (lastAt < 0 || now < lastAt) 0 else (INTERVAL_MS - (now - lastAt)).coerceAtLeast(0)

    fun record(now: Long, rx: Long, tx: Long) {
        if (remaining(now) > 0) return
        if (lastAt >= 0 && now > lastAt) {
            val seconds = (now - lastAt) / 1000f
            val incoming = (rx - received).coerceAtLeast(0) / seconds
            val outgoing = (tx - sent).coerceAtLeast(0) / seconds
            // An unchanged, full idle window can reuse its immutable list and chart.
            if (samples.size < HISTORY_SIZE || samples.any { it.first != incoming || it.second != outgoing }) {
                samples = buildList(minOf(HISTORY_SIZE, samples.size + 1)) {
                    val start = if (samples.size == HISTORY_SIZE) 1 else 0
                    for (index in start until samples.size) add(samples[index])
                    add(incoming to outgoing)
                }
            }
        } else samples = emptyList()
        received = rx
        sent = tx
        lastAt = now
    }

    companion object {
        const val INTERVAL_MS = 3_000L
        private const val HISTORY_SIZE = 40
    }
}
