package com.github.djbigmuh.minutewatcher.feature.widget

import android.content.Context
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.updateAll
import com.github.djbigmuh.minutewatcher.core.common.util.AppLogger
import kotlinx.coroutines.CancellationException
import java.io.IOException
import javax.inject.Inject

interface GlanceWidgetIdProvider {
    suspend fun getGlanceIds(context: Context): List<GlanceId>
}

class RealGlanceWidgetIdProvider
    @Inject
    constructor() : GlanceWidgetIdProvider {
        override suspend fun getGlanceIds(context: Context): List<GlanceId> =
            GlanceAppWidgetManager(context).getGlanceIds(MinutesGlanceWidget::class.java)
    }

class GlanceWidgetRenderer
    @Inject
    constructor(
        private val glanceWidgetIdProvider: GlanceWidgetIdProvider,
    ) : WidgetRenderer {
        @Suppress("TooGenericExceptionCaught")
        override suspend fun renderAll(context: Context) {
            val glanceIds =
                try {
                    glanceWidgetIdProvider.getGlanceIds(context)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLogger.w("GlanceWidgetRenderer: Failed to get glance IDs", e)
                    throw IOException("Failed to query Glance widget IDs", e)
                }

            if (glanceIds.isNotEmpty()) {
                MinutesGlanceWidget().updateAll(context)
            } else {
                AppLogger.d("GlanceWidgetRenderer: No placed widget instances found, skipping update")
            }
        }
    }
