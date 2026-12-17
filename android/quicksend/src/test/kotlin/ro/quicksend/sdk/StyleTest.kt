package ro.quicksend.sdk

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** How a message looks is worked out by the server; here it is only read. */
class StyleTest {
    private fun style(shape: String, json: String?): Message.Style =
        Message.read(JSONObject("""{"id":1,"shape":"$shape","title":"Salut"${if (json == null) "" else ""","style":$json"""}}"""), 0)!!.style

    @Test
    fun everyValueIsTaken() {
        val s = style("modal", """{"background":"#0F172A","background_to":"#7C3AED","background_image":"https://magazin.ro/iarna.jpg","veil":40,"title":"#FFFFFF","text":"#E2E8F0","font":"serif",
            "title_size":26,"body_size":18,"weight":700,"align":"left","radius":0,"border":2,"border_color":"#FDBA74","shadow":"none","padding":30,"overlay":"#431407","overlay_opacity":60,
            "close":"#FFFFFF","code_border":"#94A3B8","button":"#C2410C","button_text":"#FFEDD5","button_radius":999,"second_background":"#FED7AA","second_text":"#111827","second_border":null}""")
        assertEquals(listOf("#0F172A", "#7C3AED", "https://magazin.ro/iarna.jpg", "serif", "left", "none"), listOf(s.background, s.backgroundTo, s.backgroundImage, s.font, s.align, s.shadow))
        assertEquals(listOf(40, 26, 18, 700, 0, 2, 30, 60, 999), listOf(s.veil, s.titleSize, s.bodySize, s.weight, s.radius, s.border, s.padding, s.overlayOpacity, s.buttonRadius))
        assertEquals(listOf("#FFFFFF", "#E2E8F0", "#FDBA74", "#431407", "#FFFFFF", "#94A3B8", "#C2410C", "#FFEDD5"), listOf(s.title, s.text, s.borderColor, s.overlay, s.close, s.codeBorder, s.button, s.buttonText))
        assertEquals("#FED7AA", s.secondBackground)
        assertNull(s.secondBorder)
    }

    @Test
    fun whatIsMissingOrWrongHasAValue() {
        val plain = style("banner", null)
        assertEquals(listOf(15, 13, 16, 14), listOf(plain.titleSize, plain.bodySize, plain.radius, plain.padding))
        assertEquals("left", plain.align)
        assertNotNull(plain.secondBorder)
        val wrong = style("modal", """{"title_size":"mare","radius":-5,"font":null,"background":""}""")
        assertEquals(listOf(20, 0), listOf(wrong.titleSize, wrong.radius))
        assertEquals("#FFFFFF", wrong.background)
        assertNull(wrong.font)
    }

    @Test
    fun ourWordsAreTheServersOrRomanian() {
        fun words(said: String) = Message.read(JSONObject("""{"id":1,"shape":"modal"$said}"""), 0)!!.words.let { listOf(it.close, it.copied, it.message) }
        assertEquals(listOf("Close", "Copied", "Message"), words(""","words":{"close":"Close","copied":"Copied","message":"Message"}"""))
        assertEquals(listOf("Închide", "Copiat", "Mesaj"), words(""))
        assertEquals(listOf("Închide", "Copiat", "Mesaj"), words(""","words":{"close":"","copied":null}"""))
    }
}
