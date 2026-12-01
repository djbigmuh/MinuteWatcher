package com.github.djbigmuh.minutewatcher.feature.widget

import android.content.Context
import androidx.glance.GlanceId
import com.github.djbigmuh.minutewatcher.core.common.util.initTestLogger
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.mock
import java.io.IOException

class GlanceWidgetRendererTest {
    @Before
    fun setup() {
        initTestLogger()
    }

    @Test
    fun `lookup failure is propagated as retryable IOException`() =
        runTest {
            val renderer =
                GlanceWidgetRenderer(
                    object : GlanceWidgetIdProvider {
                        override suspend fun getGlanceIds(context: Context): List<GlanceId> =
                            throw IllegalStateException("Temporary Glance lookup failure")
                    },
                )

            val failure = runCatching { renderer.renderAll(mock()) }.exceptionOrNull()

            assertTrue(failure is IOException)
            assertEquals("Temporary Glance lookup failure", failure?.cause?.message)
        }

    @Test
    fun `empty widget ID list is treated as no placed widgets`() =
        runTest {
            val renderer =
                GlanceWidgetRenderer(
                    object : GlanceWidgetIdProvider {
                        override suspend fun getGlanceIds(context: Context): List<GlanceId> = emptyList()
                    },
                )

            renderer.renderAll(mock())
        }
}
