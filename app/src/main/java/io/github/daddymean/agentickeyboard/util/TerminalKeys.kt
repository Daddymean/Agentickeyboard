package io.github.daddymean.agentickeyboard.util

import android.view.KeyEvent

/*
 * The modifier-wrapping order (modifier down, key down, key up, modifier up) and
 * the TYPE_NULL terminal idea are adapted from wasi-master/wmkeyboard
 * (https://github.com/wasi-master/wmkeyboard), MIT License,
 * Copyright (c) 2026 Wasi Master. See the NOTICE file at the repository root.
 */

/** The keys on the terminal key row that are not Ctrl. */
enum class TerminalKey(val keyCode: Int) {
    ESC(KeyEvent.KEYCODE_ESCAPE),
    TAB(KeyEvent.KEYCODE_TAB),
    UP(KeyEvent.KEYCODE_DPAD_UP),
    DOWN(KeyEvent.KEYCODE_DPAD_DOWN),
    LEFT(KeyEvent.KEYCODE_DPAD_LEFT),
    RIGHT(KeyEvent.KEYCODE_DPAD_RIGHT)
}

/** One logical key press: the key code plus the modifiers held while it is pressed. */
data class TerminalKeyStroke(val keyCode: Int, val metaState: Int, val ctrl: Boolean)

/** One [KeyEvent] to send, as plain numbers so the mapping is testable on the JVM. */
data class TerminalKeyEventSpec(val action: Int, val keyCode: Int, val metaState: Int)

/**
 * Turns the terminal key row, and letters typed while Ctrl is armed, into real key
 * events. A terminal such as Termux reads them from the input connection like a
 * hardware keyboard, so Ctrl+C reaches the shell as Ctrl+C and not as the letter c.
 * Pure logic: no Android runtime needed.
 */
object TerminalKeys {
    const val CTRL_META = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON

    fun strokeFor(key: TerminalKey, ctrl: Boolean): TerminalKeyStroke =
        TerminalKeyStroke(key.keyCode, if (ctrl) CTRL_META else 0, ctrl)

    /**
     * The key stroke for a typed character, or null when it has no key code (for
     * example an emoji or an accented letter). The caller then types it as text.
     */
    fun strokeForChar(ch: Char, ctrl: Boolean): TerminalKeyStroke? {
        val shift = ch in 'A'..'Z'
        val keyCode = when (ch) {
            in 'a'..'z' -> KeyEvent.KEYCODE_A + (ch - 'a')
            in 'A'..'Z' -> KeyEvent.KEYCODE_A + (ch - 'A')
            in '0'..'9' -> KeyEvent.KEYCODE_0 + (ch - '0')
            ' ' -> KeyEvent.KEYCODE_SPACE
            '[' -> KeyEvent.KEYCODE_LEFT_BRACKET
            ']' -> KeyEvent.KEYCODE_RIGHT_BRACKET
            '\\' -> KeyEvent.KEYCODE_BACKSLASH
            '/' -> KeyEvent.KEYCODE_SLASH
            '-' -> KeyEvent.KEYCODE_MINUS
            '=' -> KeyEvent.KEYCODE_EQUALS
            ',' -> KeyEvent.KEYCODE_COMMA
            '.' -> KeyEvent.KEYCODE_PERIOD
            ';' -> KeyEvent.KEYCODE_SEMICOLON
            '\'' -> KeyEvent.KEYCODE_APOSTROPHE
            '`' -> KeyEvent.KEYCODE_GRAVE
            else -> return null
        }
        val meta = (if (ctrl) CTRL_META else 0) or (if (shift) KeyEvent.META_SHIFT_ON else 0)
        return TerminalKeyStroke(keyCode, meta, ctrl)
    }

    /**
     * The events for [stroke], in hardware order. With Ctrl: Ctrl down, key down,
     * key up, Ctrl up, the key events carrying the Ctrl meta state. Terminals read
     * either the meta state or the Ctrl key itself, so both are sent.
     */
    fun eventsFor(stroke: TerminalKeyStroke): List<TerminalKeyEventSpec> {
        val key = listOf(
            TerminalKeyEventSpec(KeyEvent.ACTION_DOWN, stroke.keyCode, stroke.metaState),
            TerminalKeyEventSpec(KeyEvent.ACTION_UP, stroke.keyCode, stroke.metaState)
        )
        if (!stroke.ctrl) return key
        return listOf(TerminalKeyEventSpec(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CTRL_LEFT, CTRL_META)) +
            key +
            TerminalKeyEventSpec(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_CTRL_LEFT, 0)
    }
}

/** Sticky Ctrl: arms for exactly one following key. Tapping it again disarms. */
class CtrlLatch {
    var armed: Boolean = false
        private set

    fun toggle(): Boolean {
        armed = !armed
        return armed
    }

    /** True if Ctrl was armed; either way it is disarmed afterwards. */
    fun consume(): Boolean {
        val was = armed
        armed = false
        return was
    }

    fun clear() {
        armed = false
    }
}
