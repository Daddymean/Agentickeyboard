package io.github.daddymean.agentickeyboard.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.daddymean.agentickeyboard.ui.theme.LocalKeyboardColors
import io.github.daddymean.agentickeyboard.util.TerminalKey

/**
 * One short row of terminal keys: Esc, Tab, a sticky Ctrl and the four arrows.
 * Shown in terminal editors (and anywhere when the setting is on). The keys send
 * real key events (see [io.github.daddymean.agentickeyboard.util.TerminalKeys]);
 * nothing here types text or touches learning.
 */
@Composable
fun TerminalKeyRow(
    ctrlArmed: Boolean,
    onCtrl: () -> Unit,
    onKey: (TerminalKey) -> Unit,
    modifier: Modifier = Modifier
) {
    val metrics = LocalKeyboardMetrics.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = metrics.keyGap, vertical = metrics.rowGap / 2)
            .testTag("terminal-key-row"),
        horizontalArrangement = Arrangement.spacedBy(metrics.keyGap)
    ) {
        TerminalRowKey("Esc", "Escape", "terminal-key-esc") { onKey(TerminalKey.ESC) }
        TerminalRowKey("Tab", "Tab", "terminal-key-tab") { onKey(TerminalKey.TAB) }
        TerminalRowKey("Ctrl", "Control, sticky for the next key", "terminal-key-ctrl", highlighted = ctrlArmed) { onCtrl() }
        TerminalRowKey("←", "Arrow left", "terminal-key-left") { onKey(TerminalKey.LEFT) }
        TerminalRowKey("↓", "Arrow down", "terminal-key-down") { onKey(TerminalKey.DOWN) }
        TerminalRowKey("↑", "Arrow up", "terminal-key-up") { onKey(TerminalKey.UP) }
        TerminalRowKey("→", "Arrow right", "terminal-key-right") { onKey(TerminalKey.RIGHT) }
    }
}

@Composable
private fun RowScope.TerminalRowKey(
    label: String,
    description: String,
    tag: String,
    highlighted: Boolean = false,
    onClick: () -> Unit
) {
    val colors = LocalKeyboardColors.current
    val metrics = LocalKeyboardMetrics.current
    Box(
        modifier = Modifier
            .weight(1f)
            .height(metrics.keyHeight * 0.8f)
            .clip(RoundedCornerShape(6.dp))
            .background(if (highlighted) colors.keyActive else colors.keySpecial)
            .flushHeldKeysOnPress(LocalKeyPressOrder.current)
            .clickable { onClick() }
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = description
                selected = highlighted
            }
            .testTag(tag),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = colors.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}
