package com.github.djbigmuh.minutewatcher.feature.main

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.github.djbigmuh.minutewatcher.core.designsystem.theme.MwSpacing
import com.github.djbigmuh.minutewatcher.core.model.SimCardUiModel
import com.github.djbigmuh.minutewatcher.feature.main.ui.components.ResetConfirmationDialog
import com.github.djbigmuh.minutewatcher.feature.main.ui.components.SimCardItem

/**
 * Renders SIM card list.
 * Each SIM card is rendered via SimCardListRow.
 */
@Composable
fun SimCardList(
    simCards: List<SimCardUiModel>,
    listState: LazyListState,
    highlightedSlot: Int? = null,
    onSetLimitDialog: (LimitDialogData) -> Unit,
    onResetUsage: (slot: Int, identity: String) -> Unit,
    onToggleAutoReset: (slot: Int, identity: String, enabled: Boolean) -> Unit,
    onSetDayDialog: (DayDialogData) -> Unit,
    onSetAdjustDialog: (AdjustDialogData) -> Unit,
    onShowTrafficInfo: () -> Unit,
) {
    var showResetConfirm by remember { mutableStateOf<ResetConfirmData?>(null) }

    LazyColumn(
        state = listState,
        modifier =
            Modifier
                .fillMaxSize()
                .padding(horizontal = MwSpacing.screenHorizontal),
        contentPadding = PaddingValues(bottom = 80.dp),
    ) {
        items(
            items = simCards,
            key = { it.slot },
        ) { model ->
            SimCardListRow(
                model = model,
                highlighted = highlightedSlot != null && highlightedSlot == model.slot,
                onReset = { showResetConfirm = ResetConfirmData(model.slot, model.identity) },
                onSetLimitDialog = onSetLimitDialog,
                onToggleAutoReset = onToggleAutoReset,
                onSetDayDialog = onSetDayDialog,
                onSetAdjustDialog = onSetAdjustDialog,
                onShowTrafficInfo = onShowTrafficInfo,
            )
        }
    }

    showResetConfirm?.let { confirmData ->
        key(confirmData) {
            ResetConfirmationDialog(
                onDismiss = { showResetConfirm = null },
                onConfirm = {
                    onResetUsage(confirmData.slot, confirmData.identity)
                    showResetConfirm = null
                },
            )
        }
    }
}

/**
 * Renders a single SIM card item in the list.
 */
@Composable
private data class ResetConfirmData(val slot: Int, val identity: String)

@Composable
private fun SimCardListRow(
    model: SimCardUiModel,
    highlighted: Boolean,
    onReset: () -> Unit,
    onSetLimitDialog: (LimitDialogData) -> Unit,
    onToggleAutoReset: (slot: Int, identity: String, enabled: Boolean) -> Unit,
    onSetDayDialog: (DayDialogData) -> Unit,
    onSetAdjustDialog: (AdjustDialogData) -> Unit,
    onShowTrafficInfo: () -> Unit,
) {
    SimCardItem(
        model = model,
        highlighted = highlighted,
        onSetLimits = {
            onSetLimitDialog(
                LimitDialogData(
                    model.slot,
                    model.operatorName,
                    model.minutesLimit,
                    model.trafficLimitMb,
                    model.rolloverEnabled,
                    model.identity,
                ),
            )
        },
        onResetCounters = onReset,
        onToggleAutoReset = { enabled -> onToggleAutoReset(model.slot, model.identity, enabled) },
        onEditAutoResetDay = {
            onSetDayDialog(DayDialogData(model.slot, model.autoResetDay, model.identity))
        },
        onAdjustMinutes = {
            onSetAdjustDialog(
                AdjustDialogData(model.slot, model.minutesRemaining.toFloat(), true, model.identity),
            )
        },
        onAdjustTraffic = {
            onSetAdjustDialog(
                AdjustDialogData(model.slot, model.trafficRemainingGb ?: 0f, false, model.identity),
            )
        },
        onShowTrafficInfo = onShowTrafficInfo,
    )
}
