package com.github.djbigmuh.minutewatcher.core.data

internal data class CallStartData(
    val startTimeResult: Result<Long>,
    val elapsedRealtimeResult: Result<Long>,
    val identity: String?,
    val currentIdentity: String?,
    val now: Long,
    val elapsedRealtime: Long,
    val eventElapsedRealtime: Long,
    val uptime: Long,
)
