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
    val colors: Map<String, String>, // background, text, button, button_text
    val on: String, // open, screen or event
    val value: String,
    val delay: Long,
    var left: Int?, // how many times it may still show; null: until a click
    val every: Long,
    var next: Long, // not before
) {
    /** [number] is from 1, as the server counts them; [action] is link, copy or close. */
    class Button(val number: Int, val label: String, val action: String, val url: String?)

    companion object {
        fun read(json: JSONObject, now: Long): Message? {
            val shape = json.optString("shape")
            if (json.optInt("id") <= 0 || shape !in setOf("modal", "banner", "full")) return null
            val buttons = json.optJSONArray("buttons")
            val colors = json.optJSONObject("colors")
            return Message(
                id = json.getInt("id"), shape = shape, position = json.text("position") ?: "bottom", title = json.text("title") ?: "", body = json.text("body") ?: "",
                image = json.text("image"), code = json.text("code"),
                buttons = (0 until (buttons?.length() ?: 0)).mapNotNull { i ->
                    buttons?.optJSONObject(i)?.let { Button(it.optInt("n", 1), it.text("label") ?: return@let null, it.text("action") ?: return@let null, it.text("url")) }
                },
                colors = colors?.keys()?.asSequence()?.mapNotNull { key -> colors.text(key)?.let { key to it } }?.toMap() ?: emptyMap(),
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
