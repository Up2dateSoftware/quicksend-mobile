package ro.quicksend.sdk

import java.util.Locale
import org.json.JSONObject

/** A message of the customer's, shown over the app: what it says and when. */
internal class Message private constructor(
    val id: Int,
    val shape: String, // modal, banner or full
    val position: String, // of a banner: top or bottom
    val title: String,
    val body: String,
    val image: String?,
    val code: String?,
    val buttons: List<Button>,
    val style: Style,
    val words: Words,
    val on: String, // open, screen or event
    val value: String,
    val delay: Long,
    var left: Int?, // how many times it may still show; null: until a click
    val every: Long,
    var next: Long, // not before
) {
    /** [number] is from 1, as the server counts them; [action] is link, copy or close. */
    class Button(val number: Int, val label: String, val action: String, val url: String?)

    /** The few words of ours around it, in the shop's language; in Romanian from a server that doesn't say them. */
    class Words(json: JSONObject) {
        val close = json.text("close")?.ifEmpty { null } ?: "Închide" // the cross, for who hears the screen
        val copied = json.text("copied")?.ifEmpty { null } ?: "Copiat" // on the button, once the code is copied
        val message = json.text("message")?.ifEmpty { null } ?: "Mesaj" // what opened, when it has no title
    }

    /** How it looks, worked out by the server: colours as #RRGGBB, sizes in dp. */
    class Style(private val json: JSONObject, private val banner: Boolean) {
        val background = color("background", "#FFFFFF")
        val backgroundTo = json.text("background_to") // at the bottom, when it goes from one colour to another
        val backgroundImage = json.text("background_image")
        val veil = number("veil", 0) // how much of `background` is over the picture, in percent
        val title = color("title", "#111827")
        val text = color("text", "#111827")
        val font = json.text("font") // a family of the phone or of the app; null: the phone's own
        val titleSize = number("title_size", if (banner) 15 else 20)
        val bodySize = number("body_size", if (banner) 13 else 16)
        val weight = number("weight", 600)
        val align = color("align", if (banner) "left" else "center") // left, center or right
        val radius = number("radius", if (banner) 16 else 20)
        val border = number("border", 0)
        val borderColor = color("border_color", "#CFD1D4")
        val shadow = color("shadow", "soft") // of a banner: none, soft or strong
        val padding = number("padding", if (banner) 14 else 22)
        val overlay = color("overlay", "#000000")
        val overlayOpacity = number("overlay_opacity", 45)
        val close = color("close", "#111827")
        val codeBorder = color("code_border", "#94979E")
        val button = color("button", "#111827")
        val buttonText = color("button_text", "#FFFFFF")
        val buttonRadius = number("button_radius", if (banner) 9 else 12) // 999: round
        val secondBackground = json.text("second_background")
        val secondText = color("second_text", "#111827")

        /** Left out, it has an outline; said to be null, it has none. */
        val secondBorder = if (json.has("second_border")) json.text("second_border") else "#CFD1D4"

        private fun color(key: String, otherwise: String): String = json.text(key)?.ifEmpty { null } ?: otherwise

        private fun number(key: String, otherwise: Int): Int = if (json.isNull(key)) otherwise else maxOf(0, json.optInt(key, otherwise))
    }

    companion object {
        fun read(json: JSONObject, now: Long): Message? {
            val shape = json.optString("shape")
            if (json.optInt("id") <= 0 || shape !in setOf("modal", "banner", "full")) return null
            val buttons = json.optJSONArray("buttons")
            return Message(
                id = json.getInt("id"), shape = shape, position = json.text("position") ?: "bottom", title = json.text("title") ?: "", body = json.text("body") ?: "",
                image = json.text("image"), code = json.text("code"),
                buttons = (0 until (buttons?.length() ?: 0)).mapNotNull { i ->
                    buttons?.optJSONObject(i)?.let { Button(it.optInt("n", 1), it.text("label") ?: return@let null, it.text("action") ?: return@let null, it.text("url")) }
                },
                style = Style(json.optJSONObject("style") ?: JSONObject(), banner = shape == "banner"),
                words = Words(json.optJSONObject("words") ?: JSONObject()),
                on = json.text("on") ?: "open", value = Messages.same(json.text("value")), delay = json.optLong("delay") * 1000,
                left = if (json.isNull("left")) null else json.optInt("left"), every = json.optLong("every") * 1000, next = now + json.optLong("wait") * 1000,
            )
        }

        private fun JSONObject.text(key: String): String? = if (isNull(key)) null else optString(key)
    }
}

/**
 * Which message shows and when: one at a time, at its moment, as often as it may. It knows nothing of
 * the network or of the screen; the engine asks the server and tells it what happened to each.
 */
internal class Messages(private val show: (Message) -> Unit) {
    private var list: List<Message> = emptyList()
    private var loaded = false

    /** What happened before the server answered, in order. */
    private val moments = ArrayDeque<Pair<String, String>>()
    private var planned: Pair<Message, Long>? = null
    var showing: Message? = null
        private set
    var held = false

    /** Someone else, or an opening that has to wait for what the server says now. */
    fun unload(keepMoments: Boolean) {
        loaded = false
        list = emptyList()
        planned = null
        if (!keepMoments) moments.clear()
    }

    fun load(messages: List<Message>, now: Long) {
        list = messages
        loaded = true
        // A message planned before may be over, or someone else's.
        planned?.let { (message) -> if (messages.none { it.id == message.id }) planned = null }
        val before = moments.toList()
        moments.clear()
        for ((on, value) in before) if (planned == null && showing == null) happened(on, value, now)
    }

    fun happened(on: String, name: String, now: Long) {
        val value = same(name)
        // Gone from its screen before its time.
        if (on == "screen" && planned?.first?.let { it.on == "screen" && it.value != value } == true) planned = null
        if (!loaded) {
            moments.addLast(on to value)
            if (moments.size > MAX_MOMENTS) moments.removeFirst()
            return
        }
        if (planned != null || showing != null) return
        val message = list.firstOrNull { it.on == on && (on == "open" || it.value == value) && (it.left ?: 1) > 0 && now >= it.next } ?: return
        planned = message to now + message.delay
        tick(now)
    }

    fun tick(now: Long) {
        val (message, at) = planned ?: return
        if (held || showing != null || now < at) return
        planned = null
        showing = message
        show(message)
    }

    /** It is on the screen. */
    fun shown(now: Long) {
        val message = list.firstOrNull { it.id == showing?.id } ?: return
        message.left = message.left?.minus(1)
        message.next = now + message.every
    }

    fun gone(clicked: Boolean) {
        val message = showing
        if (clicked && message != null) list = list.filter { it.id != message.id }
        showing = null
    }

    fun background() {
        planned = null
    }

    val wake: Long? get() = if (held || showing != null) null else planned?.second

    companion object {
        const val MAX_MOMENTS = 20

        fun same(name: String?): String = (name ?: "").trim().lowercase(Locale.ROOT)
    }
}
