package pl.routeplanner.routing

import com.graphhopper.routing.querygraph.VirtualEdgeIteratorState
import com.graphhopper.routing.weighting.Weighting
import com.graphhopper.util.EdgeIteratorState
import com.graphhopper.util.GHUtility
import java.util.BitSet

/**
 * O(1) BitSet-backed [Weighting] wrapper that penalizes edges inside a precomputed
 * outbound corridor (e.g., 40 m buffer around the outbound leg of a loop) by multiplying
 * their routing weight by [penaltyMultiplier] (>= 1.0).
 *
 * MATHEMATICAL INVARIANT (LM ADMISSIBILITY):
 * Because `penaltyMultiplier >= 1.0`, every edge's weight is `>= delegate.calcEdgeWeight(...)`.
 * Therefore, the precomputed Landmark (LM) lower-bound heuristic remains 100% admissible and fast!
 * And because the penalty is finite (never Infinity), essential choke points like a single bridge
 * or exit road remain routable when no disjoint alternative exists.
 */
class CorridorPenaltyWeighting(
    private val delegate: Weighting,
    private val penalizedEdges: BitSet,
    private val penaltyMultiplier: Double = DEFAULT_PENALTY_MULTIPLIER
) : Weighting {

    init {
        require(penaltyMultiplier >= 1.0 && !penaltyMultiplier.isNaN() && !penaltyMultiplier.isInfinite()) {
            "penaltyMultiplier must be a finite value >= 1.0 to preserve LM admissibility, got $penaltyMultiplier"
        }
    }

    override fun calcMinWeightPerDistance(): Double = delegate.calcMinWeightPerDistance()

    override fun calcEdgeWeight(edgeState: EdgeIteratorState, reverse: Boolean): Double {
        val baseWeight = delegate.calcEdgeWeight(edgeState, reverse)
        if (baseWeight.isInfinite() || baseWeight <= 0.0) return baseWeight
        val baseEdgeId = resolveBaseEdgeId(edgeState)
        return if (baseEdgeId >= 0 && penalizedEdges.get(baseEdgeId)) {
            baseWeight * penaltyMultiplier
        } else {
            baseWeight
        }
    }

    override fun calcEdgeMillis(edgeState: EdgeIteratorState, reverse: Boolean): Long =
        delegate.calcEdgeMillis(edgeState, reverse)

    override fun calcTurnWeight(inEdge: Int, viaNode: Int, outEdge: Int): Double =
        delegate.calcTurnWeight(inEdge, viaNode, outEdge)

    override fun calcTurnMillis(inEdge: Int, viaNode: Int, outEdge: Int): Long =
        delegate.calcTurnMillis(inEdge, viaNode, outEdge)

    override fun hasTurnCosts(): Boolean = delegate.hasTurnCosts()

    override fun getName(): String = delegate.name

    private fun resolveBaseEdgeId(edgeState: EdgeIteratorState): Int {
        return if (edgeState is VirtualEdgeIteratorState) {
            GHUtility.getEdgeFromEdgeKey(edgeState.originalEdgeKey)
        } else {
            edgeState.edge
        }
    }

    companion object {
        const val DEFAULT_PENALTY_MULTIPLIER = 5.0
        const val HINT_KEY = "routeplanner.corridor_penalty_id"
    }
}
