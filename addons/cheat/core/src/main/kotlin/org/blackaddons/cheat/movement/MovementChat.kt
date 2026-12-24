package org.blackaddons.cheat.movement

import org.blackaddons.api.Platform
import org.blackaddons.api.chat.ChatMessage
import org.blackaddons.api.ui.theme.Theme
import org.blackaddons.api.util.I18n
import java.awt.Color

/** Movement Recorder chat lines, with the mod's prefix. */
internal object MovementChat {
    private val OK = Color(124, 224, 162)
    private val FAIL = Color(255, 120, 120)
    private val BODY = Color(0xAAAAAA)

    val tr = I18n.scope("blackaddons.movement")

    fun ok(text: String) = Platform.chat.local(line(text, OK))

    fun fail(text: String) = Platform.chat.local(line(text, FAIL))

    fun line(text: String, color: Color = BODY): ChatMessage = ChatMessage.build {
        appendGradient(I18n.tr("blackaddons.chat.prefix"), Theme.BRAND_FROM, Theme.BRAND_TO, bold = true)
        append(text, color)
    }

    fun okLine(text: String): ChatMessage = line(text, OK)

    fun failLine(text: String): ChatMessage = line(text, FAIL)
}
