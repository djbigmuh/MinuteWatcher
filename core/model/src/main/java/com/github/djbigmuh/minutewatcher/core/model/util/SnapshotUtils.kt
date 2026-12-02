package com.github.djbigmuh.minutewatcher.core.model.util

import com.github.djbigmuh.minutewatcher.core.model.Constants
import com.github.djbigmuh.minutewatcher.core.model.GlobalSnapshot

/**
 * Utility for GlobalSnapshot processing.
 */
object SnapshotUtils {
    /**
     * Calculates the content hash of a snapshot to detect significant data changes.
     *
     * The hash includes only fields that affect visual presentation or widget logic:
     * - Limits, used, and remaining values (minutes/bytes).
     * - Package validity periods.
     * - Data source type (system/manual).
     * - Auto-reset settings (day of month).
     * - Operator name and brand key (the widget icon depends on the brand key).
     *
     * Excluded:
     * - Timestamps (lastUpdateTime, timestamp) — to avoid infinite update loops.
     * - [GlobalSnapshot.revision] is intentionally excluded as it's a technical counter for refresh().
     * - [com.github.djbigmuh.minutewatcher.core.model.SimSnapshot.autoReset]
     *   (auto-reset enabled flag) is intentionally excluded as it does
     *   not affect the visual presentation of the widget.
     */
    fun calculateContentHash(snapshot: GlobalSnapshot): Int {
        var result = snapshot.version.hashCode()
        result = HASH_MULTIPLIER * result + snapshot.capabilities.hashCode()
        // WidgetUiMapper renders a different state for the EMPTY_TIMESTAMP sentinel.
        result = HASH_MULTIPLIER * result + (snapshot.timestamp == Constants.Data.EMPTY_TIMESTAMP).hashCode()

        val content =
            snapshot.simSnapshots
                .sortedBy { it.slot }
                .map { sim ->
                    listOf(
                        sim.slot,
                        sim.identity,
                        sim.operatorName,
                        sim.brandKey,
                        sim.autoResetDay,
                        sim.entities.values
                            .sortedBy { it.packageType }
                            .map { entity ->
                                // Exclude lastUpdateTime for hash stability
                                listOf(
                                    entity.id,
                                    entity.simSlot,
                                    entity.operatorName,
                                    entity.packageType,
                                    entity.limit,
                                    entity.used,
                                    entity.remaining,
                                    entity.unit,
                                    entity.periodStart,
                                    entity.periodEnd,
                                    entity.sourceType,
                                )
                            },
                    )
                }

        result = HASH_MULTIPLIER * result + content.hashCode()
        return result
    }

    /**
     * Standard prime multiplier used for hashing algorithms.
     */
    private const val HASH_MULTIPLIER = 31
}
