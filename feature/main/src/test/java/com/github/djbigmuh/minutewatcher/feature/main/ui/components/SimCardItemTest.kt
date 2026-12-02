package com.github.djbigmuh.minutewatcher.feature.main.ui.components

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.github.djbigmuh.minutewatcher.core.model.SimCardUiModel
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import com.github.djbigmuh.minutewatcher.core.resources.R as coreR

// UI-infra SDK pin: Espresso InputManager reflection fails on SDK > 35 in Robolectric
@Config(qualifiers = "en", sdk = [35])
@RunWith(RobolectricTestRunner::class)
class SimCardItemTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `traffic limit text uses effective limit with adjustment`() {
        val model =
            createMockSimCard(
                trafficLimitMb = 1024, // 1 GB
                trafficAdjustmentGb = 0.5f,
                effectiveTrafficLimitGb = 1.5f,
                isTrafficLimitSet = true,
            )

        composeTestRule.setContent {
            SimCardItem(model = model)
        }

        // Search for text containing "1.5" (effective limit)
        composeTestRule.onNodeWithText("1.5", substring = true).assertIsDisplayed()
    }

    @Test
    fun `traffic adjustment mark is visible when adjustment is non zero`() {
        val model =
            createMockSimCard(
                trafficAdjustmentGb = 0.5f,
                isTrafficLimitSet = true,
            )

        composeTestRule.setContent {
            SimCardItem(model = model)
        }

        // Adjustment mark shows the adjustment value itself
        composeTestRule.onNodeWithText("+0.5", substring = true).assertIsDisplayed()
    }

    @Test
    fun `negative minutes adjustment label displays minus sign without plus`() {
        val model = createMockSimCard(manualAdjustment = -30)

        composeTestRule.setContent {
            SimCardItem(model = model)
        }

        composeTestRule.onNodeWithText("-30", substring = true).assertIsDisplayed()
        composeTestRule.onNodeWithText("+-", substring = true).assertDoesNotExist()
    }

    @Test
    fun `positive minutes adjustment label displays plus sign`() {
        val model = createMockSimCard(manualAdjustment = 30)

        composeTestRule.setContent {
            SimCardItem(model = model)
        }

        composeTestRule.onNodeWithText("+30", substring = true).assertIsDisplayed()
    }

    @Test
    fun `adjustment labels separate value and unit with space`() {
        val model =
            createMockSimCard(
                manualAdjustment = 30,
                trafficAdjustmentGb = 0.5f,
                isTrafficLimitSet = true,
            )

        composeTestRule.setContent {
            SimCardItem(model = model)
        }

        composeTestRule.onNodeWithText("+30 min.", substring = true).assertIsDisplayed()
        composeTestRule.onNodeWithText("+0.5 GB", substring = true).assertIsDisplayed()
    }

    @Test
    fun `highlighted true renders testTag and card content`() {
        val model = createMockSimCard()

        composeTestRule.setContent {
            SimCardItem(model = model, highlighted = true)
        }

        composeTestRule.onNodeWithTag("sim_card_highlighted").assertIsDisplayed()
        composeTestRule.onNodeWithText("MTS").assertIsDisplayed()
    }

    @Test
    fun `highlighted false does not render testTag but renders card content`() {
        val model = createMockSimCard()

        composeTestRule.setContent {
            SimCardItem(model = model, highlighted = false)
        }

        composeTestRule.onNodeWithTag("sim_card_highlighted").assertDoesNotExist()
        composeTestRule.onNodeWithText("MTS").assertIsDisplayed()
    }

    @Test
    fun `traffic remaining placeholder uses value placeholder resource when remaining is null`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val model =
            createMockSimCard(
                trafficLimitMb = 1024,
                effectiveTrafficLimitGb = 1.0f,
                isTrafficLimitSet = true,
                trafficRemainingGb = null,
                minutesLimit = 100,
                effectiveMinutesLimit = 100,
                isMinutesLimitSet = true,
                minutesRemaining = 100,
                manualAdjustment = 0,
            )

        composeTestRule.setContent {
            SimCardItem(model = model)
        }

        val placeholder = context.getString(coreR.string.value_placeholder)
        composeTestRule.onNodeWithText(placeholder).assertIsDisplayed()
        composeTestRule.onNodeWithText("-").assertDoesNotExist()
    }

    @Test
    fun `minutes placeholder is not editable when no minutes limit is configured`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val model =
            createMockSimCard(
                minutesLimit = 0,
                effectiveMinutesLimit = 0,
                isMinutesLimitSet = false,
                minutesRemaining = 0,
            )

        composeTestRule.setContent {
            SimCardItem(model = model)
        }

        val placeholder = context.getString(coreR.string.value_placeholder)
        composeTestRule.onNodeWithText(placeholder).assertIsDisplayed()
        composeTestRule
            .onNodeWithContentDescription(context.getString(coreR.string.adjust_minutes_content_desc))
            .assertDoesNotExist()
    }

    @Test
    fun `minutes adjustment remains editable when a limit or adjustment is configured`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val model =
            createMockSimCard(
                minutesLimit = 100,
                effectiveMinutesLimit = 100,
                isMinutesLimitSet = true,
                minutesRemaining = 80,
            )

        composeTestRule.setContent {
            SimCardItem(model = model)
        }

        composeTestRule
            .onNodeWithContentDescription(context.getString(coreR.string.adjust_minutes_content_desc))
            .assertIsDisplayed()
    }

    private fun createMockSimCard(
        trafficLimitMb: Int = 0,
        trafficAdjustmentGb: Float = 0f,
        effectiveTrafficLimitGb: Float = 0f,
        isTrafficLimitSet: Boolean = false,
        manualAdjustment: Int = 0,
        trafficRemainingGb: Float? = if (isTrafficLimitSet) 1f else null,
        minutesLimit: Int = 0,
        effectiveMinutesLimit: Int = 0,
        isMinutesLimitSet: Boolean = false,
        minutesRemaining: Int = 0,
    ) = SimCardUiModel(
        slot = 0,
        identity = "sim1",
        operatorName = "MTS",
        iconRes = coreR.drawable.ic_unknown,
        minutesUsed = 0,
        minutesLimit = minutesLimit,
        manualAdjustment = manualAdjustment,
        minutesRemaining = minutesRemaining,
        effectiveMinutesLimit = effectiveMinutesLimit,
        isMinutesLimitSet = isMinutesLimitSet,
        trafficUsedMb = 0f,
        trafficLimitMb = trafficLimitMb,
        trafficRemainingGb = trafficRemainingGb,
        effectiveTrafficLimitGb = effectiveTrafficLimitGb,
        trafficAdjustmentGb = trafficAdjustmentGb,
        isTrafficLimitSet = isTrafficLimitSet,
        autoResetEnabled = false,
        autoResetDay = 1,
        rolloverEnabled = false,
    )
}
