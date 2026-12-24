package org.blackaddons.core.ui.screen.actions.fields

import org.blackaddons.api.ui.layout.LayoutBuilder
import org.blackaddons.api.ui.render.Render
import org.blackaddons.api.ui.theme.Fonts
import org.blackaddons.api.ui.theme.TextStyle
import org.blackaddons.api.ui.theme.Theme
import org.blackaddons.api.ui.widget.CharInput
import org.blackaddons.api.ui.widget.InlineNumberEditor
import org.blackaddons.api.ui.widget.KeyInput
import org.blackaddons.api.ui.widget.MouseButtonInput
import org.blackaddons.api.ui.widget.MouseDragInput
import org.blackaddons.api.ui.widget.MouseScrollInput
import org.blackaddons.api.ui.widget.Slider
import org.blackaddons.api.ui.widget.UiMouse
import org.blackaddons.api.ui.widget.Widget
import org.blackaddons.api.util.formatDecimals

/**
 * A labelled slider whose number can be clicked and typed, like the old editors had. Typed values are clamped to the
 * slider's range.
 */
internal class TypedSlider(
    val slider: Slider,
    private val decimals: Int,
    private val suffix: String = "",
) : Widget {

    private val typed = InlineNumberEditor { slider.value = it.coerceIn(slider.min, slider.max) }

    val value: Double get() = slider.value

    override val width: Float get() = slider.width
    override val height: Float get() = CELL_HEIGHT

    override var focused: Boolean
        get() = typed.editing
        set(value) {
            if (!value) typed.commit()
        }

    override fun draw(x: Float, y: Float) = render(x, y, slider.width, UiMouse.x, UiMouse.y, "")

    fun section(builder: LayoutBuilder, label: String, w: Float, mouseX: Float, mouseY: Float) {
        builder.cell(w, CELL_HEIGHT) { cx, cy -> render(cx, cy, w, mouseX, mouseY, label) }
    }

    private fun render(x: Float, y: Float, w: Float, mouseX: Float, mouseY: Float, label: String) {
        val prefix = "$label: "
        val prefixW = Render.textWidth(prefix, TextStyle.SMALL_MUTED_MEDIUM)
        Render.text(prefix, x, y, TextStyle.SMALL_MUTED_MEDIUM)
        if (typed.editing) {
            typed.render(x + prefixW, y - INPUT_LIFT, (w - prefixW).coerceAtMost(INPUT_WIDTH), INPUT_HEIGHT, mouseX, mouseY)
        } else {
            val text = slider.value.formatDecimals(decimals) + suffix
            // The number reads as clickable: brighter than the label.
            Render.text(text, x + prefixW, y, Theme.FONT_SMALL, Theme.TEXT_PRIMARY, Fonts.medium)
            val textW = Render.textWidth(text, Theme.FONT_SMALL, Fonts.medium)
            typed.markValue(x + prefixW - HIT_PAD, y - HIT_PAD, textW + HIT_PAD * 2f, LABEL_HEIGHT + HIT_PAD)
        }
        slider.render(x, y + SLIDER_OFFSET, w, SLIDER_HEIGHT, mouseX, mouseY)
    }

    override fun mouseClicked(mouse: MouseButtonInput): Boolean {
        if (typed.mouseClicked(mouse) { slider.value.formatDecimals(decimals) }) return true
        return slider.mouseClicked(mouse)
    }

    override fun mouseReleased(mouse: MouseButtonInput): Boolean = typed.mouseReleased(mouse) || slider.mouseReleased(mouse)

    override fun mouseDragged(drag: MouseDragInput): Boolean = typed.mouseDragged(drag) || slider.mouseDragged(drag)

    override fun mouseScrolled(wheel: MouseScrollInput): Boolean = slider.mouseScrolled(wheel)

    override fun keyPressed(key: KeyInput): Boolean = typed.keyPressed(key)

    override fun charTyped(typed: CharInput): Boolean = this.typed.charTyped(typed)

    private companion object {
        const val CELL_HEIGHT = 28f
        const val SLIDER_OFFSET = 12f
        const val SLIDER_HEIGHT = 16f
        const val LABEL_HEIGHT = 10f
        const val HIT_PAD = 2f
        const val INPUT_WIDTH = 70f
        const val INPUT_HEIGHT = 13f
        const val INPUT_LIFT = 2f
    }
}
