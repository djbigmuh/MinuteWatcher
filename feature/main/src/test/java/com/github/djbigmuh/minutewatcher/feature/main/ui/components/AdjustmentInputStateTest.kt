package com.github.djbigmuh.minutewatcher.feature.main.ui.components

import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
class AdjustmentInputStateTest {
    private val defaultLocale = Locale.US
    private val franceLocale = Locale.FRANCE

    @Test
    fun `focus gained sets pending flag and selects all text`() {
        val state = AdjustmentInputState("380", isMinutes = true)
        state.onFocusChanged(true)

        assertTrue(state.selectAllPending)
        assertEquals(0, state.text.selection.min)
        assertEquals(3, state.text.selection.max)
    }

    @Test
    fun `selection only event on focus absorbs click and restores full selection`() {
        val state = AdjustmentInputState("380", isMinutes = true)
        state.onFocusChanged(true)

        state.onTextChange(TextFieldValue("380", selection = TextRange(1)))

        assertFalse(state.selectAllPending)
        assertEquals(0, state.text.selection.min)
        assertEquals(3, state.text.selection.max)
    }

    @Test
    fun `typing digit after focus absorption replaces initial text completely`() {
        val state = AdjustmentInputState("380", isMinutes = true)
        state.onFocusChanged(true)
        state.onTextChange(TextFieldValue("380", selection = TextRange(1)))

        state.onTextChange(TextFieldValue("7", selection = TextRange(1)))

        assertEquals("7", state.text.text)
    }

    @Test
    fun `leading zeros are removed for minutes`() {
        val state = AdjustmentInputState("0", isMinutes = true)
        state.onTextChange(TextFieldValue("007", selection = TextRange(3)))

        assertEquals("7", state.text.text)
    }

    @Test
    fun `exceeding max length for minutes is ignored`() {
        val state = AdjustmentInputState("123", isMinutes = true)
        state.onTextChange(TextFieldValue("1234567", selection = TextRange(7)))

        assertEquals("123", state.text.text)
    }

    @Test
    fun `exceeding max length for traffic is ignored`() {
        val state = AdjustmentInputState("1.5", isMinutes = false)
        state.onTextChange(TextFieldValue("12345678901", selection = TextRange(11)))

        assertEquals("1.5", state.text.text)
    }

    @Test
    fun `decimal comma is preserved as typed and parsed correctly by validator`() {
        val state = AdjustmentInputState("1,5", isMinutes = false)
        state.onTextChange(TextFieldValue("1,5", selection = TextRange(3)))

        assertEquals("1,5", state.text.text)

        val validationResult =
            AdjustmentValidator.validate(
                text = state.text.text,
                isMinutes = false,
                locale = franceLocale,
                invalidNumberMsg = "Invalid number",
                invalidRangeMsg = "Invalid range",
            )
        assertTrue(validationResult is AdjustmentValidationResult.Valid)
        assertEquals(1.5f, (validationResult as AdjustmentValidationResult.Valid).value, 0.001f)
    }

    @Test
    fun `non numeric text is preserved as typed and validator returns invalid number error`() {
        val state = AdjustmentInputState("abc", isMinutes = true)
        state.onTextChange(TextFieldValue("abc", selection = TextRange(3)))

        assertEquals("abc", state.text.text)

        val validationResult =
            AdjustmentValidator.validate(
                text = state.text.text,
                isMinutes = true,
                locale = defaultLocale,
                invalidNumberMsg = "Invalid number",
                invalidRangeMsg = "Invalid range",
            )
        assertTrue(validationResult is AdjustmentValidationResult.Invalid)
    }

    private val dummySaverScope = SaverScope { true }

    @Test
    fun `saver saves and restores typed text and non empty errorText`() {
        val original = AdjustmentInputState("100", isMinutes = true)
        original.text = TextFieldValue("250", selection = TextRange(3))
        original.errorText = "Invalid input"

        val saver: Saver<AdjustmentInputState, Any> = AdjustmentInputState.saver(defaultLocale)
        val saved = with(saver) { dummySaverScope.save(original) }
        assertNotNull(saved)

        val restored = saver.restore(saved!!)
        assertNotNull(restored)
        assertEquals("250", restored!!.text.text)
        assertEquals("Invalid input", restored.errorText)
        assertEquals(true, restored.isMinutes)
    }

    @Test
    fun `saver preserves original input when restoring edited zero traffic value`() {
        val original = AdjustmentInputState("1.0", isMinutes = false)
        original.text = TextFieldValue("0.0", selection = TextRange(3))

        val saver: Saver<AdjustmentInputState, Any> = AdjustmentInputState.saver(defaultLocale)
        val saved = with(saver) { dummySaverScope.save(original) }
        assertNotNull(saved)

        val restored = saver.restore(saved!!)
        assertNotNull(restored)
        assertEquals("1.0", restored!!.initialText)
        assertEquals("0.0", restored.text.text)

        restored.text = TextFieldValue("0.0", selection = TextRange(3))
        restored.onTextChange(TextFieldValue("0.05", selection = TextRange(4)))

        assertEquals("0.05", restored.text.text)
    }

    @Test
    fun `legacy saver state does not treat edited zero as pristine input`() {
        val saver: Saver<AdjustmentInputState, Any> = AdjustmentInputState.saver(defaultLocale)
        val restored = saver.restore(listOf("0.0", "", false))

        assertNotNull(restored)
        assertEquals("", restored!!.initialText)
        restored.text = TextFieldValue("0.0", selection = TextRange(3))
        restored.onTextChange(TextFieldValue("0.05", selection = TextRange(4)))

        assertEquals("0.05", restored.text.text)
    }

    @Test
    fun `saver restores null errorText when saved errorText is empty`() {
        val original = AdjustmentInputState("100", isMinutes = false)
        original.text = TextFieldValue("2.5")
        original.errorText = null

        val saver: Saver<AdjustmentInputState, Any> = AdjustmentInputState.saver(defaultLocale)
        val saved = with(saver) { dummySaverScope.save(original) }
        assertNotNull(saved)

        val restored = saver.restore(saved!!)
        assertNotNull(restored)
        assertEquals("2.5", restored!!.text.text)
        assertNull(restored.errorText)
        assertEquals(false, restored.isMinutes)
    }
}
