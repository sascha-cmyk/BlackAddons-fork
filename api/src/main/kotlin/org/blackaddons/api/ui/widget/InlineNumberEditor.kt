package org.blackaddons.api.ui.widget

import org.blackaddons.api.ui.layout.Rect
import org.blackaddons.api.ui.theme.Fonts
import org.blackaddons.api.ui.theme.Theme
import org.blackaddons.api.ui.widget.text.TextInput

/**
 * Click a slider's number to type one. The owner draws its value text as usual and reports where with [markValue];
 * a left click there swaps the text for an input. Enter or a click elsewhere applies it, Esc cancels. A comma counts as
 * the decimal point. What [onCommit] gets is unclamped: the owner clamps it.
 */
class InlineNumberEditor(private val onCommit: (Double) -> Unit) {

    private val valueBounds = Rect()

    private val input = TextInput(charFilter = { it.isDigit() || it == '.' || it == ',' || it == '-' }).apply {
        fontSize = Theme.FONT_SMALL
        font = Fonts.regular
        blurOnClickOutside = false
        onEnter = { commit() }
        onEscape = { cancel() }
    }

    var editing: Boolean = false
        private set

    /** Where the value text was drawn this frame. */
    fun markValue(x: Float, y: Float, w: Float, h: Float) = valueBounds.set(x, y, w, h)

    fun render(x: Float, y: Float, w: Float, h: Float, mouseX: Float, mouseY: Float) =
        input.render(x, y, w, h, mouseX, mouseY)

    fun start(text: String) {
        input.text = text
        input.focused = true
        input.editor.selectAll()
        editing = true
    }

    fun commit() {
        if (!editing) return
        val parsed = input.text.trim().replace(',', '.').toDoubleOrNull()
        stop()
        if (parsed != null && parsed.isFinite()) onCommit(parsed)
    }

    fun cancel() = stop()

    private fun stop() {
        editing = false
        input.focused = false
        valueBounds.clear()
    }

    /** [currentText] fills the input when editing starts. True if the click was used. */
    fun mouseClicked(mouse: MouseButtonInput, currentText: () -> String): Boolean {
        if (editing) {
            if (input.contains(mouse.x, mouse.y)) return input.mouseClicked(mouse)
            commit()
            return false
        }
        if (mouse.isLeft && valueBounds.has(mouse.x, mouse.y)) {
            start(currentText())
            return true
        }
        return false
    }

    fun mouseReleased(mouse: MouseButtonInput): Boolean = editing && input.mouseReleased(mouse)

    fun mouseDragged(drag: MouseDragInput): Boolean = editing && input.mouseDragged(drag)

    fun keyPressed(key: KeyInput): Boolean = editing && input.keyPressed(key)

    fun charTyped(typed: CharInput): Boolean = editing && input.charTyped(typed)
}
