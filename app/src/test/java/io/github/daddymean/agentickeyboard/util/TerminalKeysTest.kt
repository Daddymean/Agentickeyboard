package io.github.daddymean.agentickeyboard.util

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalKeysTest {

    private val ctrlMeta = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON

    @Test
    fun `each row key maps to its real key code`() {
        assertEquals(KeyEvent.KEYCODE_ESCAPE, TerminalKey.ESC.keyCode)
        assertEquals(KeyEvent.KEYCODE_TAB, TerminalKey.TAB.keyCode)
        assertEquals(KeyEvent.KEYCODE_DPAD_UP, TerminalKey.UP.keyCode)
        assertEquals(KeyEvent.KEYCODE_DPAD_DOWN, TerminalKey.DOWN.keyCode)
        assertEquals(KeyEvent.KEYCODE_DPAD_LEFT, TerminalKey.LEFT.keyCode)
        assertEquals(KeyEvent.KEYCODE_DPAD_RIGHT, TerminalKey.RIGHT.keyCode)
    }

    @Test
    fun `a key without Ctrl is exactly one down and one up with no modifiers`() {
        TerminalKey.entries.forEach { key ->
            assertEquals(
                listOf(
                    TerminalKeyEventSpec(KeyEvent.ACTION_DOWN, key.keyCode, 0),
                    TerminalKeyEventSpec(KeyEvent.ACTION_UP, key.keyCode, 0)
                ),
                TerminalKeys.eventsFor(TerminalKeys.strokeFor(key, ctrl = false))
            )
        }
    }

    @Test
    fun `a key with Ctrl is wrapped in Ctrl down and up and carries the Ctrl meta state`() {
        assertEquals(
            listOf(
                TerminalKeyEventSpec(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CTRL_LEFT, ctrlMeta),
                TerminalKeyEventSpec(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, ctrlMeta),
                TerminalKeyEventSpec(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_LEFT, ctrlMeta),
                TerminalKeyEventSpec(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_CTRL_LEFT, 0)
            ),
            TerminalKeys.eventsFor(TerminalKeys.strokeFor(TerminalKey.LEFT, ctrl = true))
        )
    }

    @Test
    fun `Ctrl plus a typed letter is Ctrl+key, not the letter`() {
        val stroke = TerminalKeys.strokeForChar('c', ctrl = true)!!
        assertEquals(KeyEvent.KEYCODE_C, stroke.keyCode)
        assertTrue(stroke.metaState and KeyEvent.META_CTRL_ON != 0)
        val events = TerminalKeys.eventsFor(stroke)
        assertEquals(4, events.size)
        assertEquals(KeyEvent.KEYCODE_CTRL_LEFT, events.first().keyCode)
        assertEquals(KeyEvent.KEYCODE_CTRL_LEFT, events.last().keyCode)
        assertTrue(events.filter { it.keyCode == KeyEvent.KEYCODE_C }.all { it.metaState and KeyEvent.META_CTRL_ON != 0 })
    }

    @Test
    fun `typed characters map to key codes`() {
        assertEquals(KeyEvent.KEYCODE_A, TerminalKeys.strokeForChar('a', true)!!.keyCode)
        assertEquals(KeyEvent.KEYCODE_Z, TerminalKeys.strokeForChar('z', true)!!.keyCode)
        assertEquals(KeyEvent.KEYCODE_0, TerminalKeys.strokeForChar('0', true)!!.keyCode)
        assertEquals(KeyEvent.KEYCODE_9, TerminalKeys.strokeForChar('9', true)!!.keyCode)
        assertEquals(KeyEvent.KEYCODE_SPACE, TerminalKeys.strokeForChar(' ', true)!!.keyCode)
        assertEquals(KeyEvent.KEYCODE_LEFT_BRACKET, TerminalKeys.strokeForChar('[', true)!!.keyCode)
        assertEquals(KeyEvent.KEYCODE_BACKSLASH, TerminalKeys.strokeForChar('\\', true)!!.keyCode)
        assertEquals(KeyEvent.KEYCODE_SLASH, TerminalKeys.strokeForChar('/', true)!!.keyCode)
    }

    @Test
    fun `an upper-case letter adds shift`() {
        val upper = TerminalKeys.strokeForChar('C', ctrl = true)!!
        assertEquals(KeyEvent.KEYCODE_C, upper.keyCode)
        assertTrue(upper.metaState and KeyEvent.META_SHIFT_ON != 0)
        assertEquals(0, TerminalKeys.strokeForChar('c', ctrl = true)!!.metaState and KeyEvent.META_SHIFT_ON)
    }

    @Test
    fun `a character with no key code has no stroke`() {
        assertNull(TerminalKeys.strokeForChar('é', true))
        assertNull(TerminalKeys.strokeForChar('\uD83D', true)) // half of an emoji
        assertNull(TerminalKeys.strokeForChar('\u0000', true))
    }

    @Test
    fun `Ctrl latch is one-shot`() {
        val latch = CtrlLatch()
        assertFalse(latch.armed)
        assertFalse(latch.consume())

        assertTrue(latch.toggle())
        assertTrue(latch.armed)
        assertTrue(latch.consume())
        assertFalse(latch.armed)
        assertFalse(latch.consume())
    }

    @Test
    fun `tapping Ctrl again disarms and clear disarms`() {
        val latch = CtrlLatch()
        latch.toggle()
        assertFalse(latch.toggle())
        assertFalse(latch.armed)

        latch.toggle()
        latch.clear()
        assertFalse(latch.armed)
    }
}
