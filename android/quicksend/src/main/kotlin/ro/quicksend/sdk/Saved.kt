package ro.quicksend.sdk

import org.json.JSONArray
import org.json.JSONObject

/** What stays on the disk between two openings of the app. */
internal class Saved {
    class Event(val visitor: String, val id: String, val at: Long, val json: String)

    /** [sent] is what the server knows about it ([Engine.deviceSignature]). */
    class Device(val kind: String, val id: String, val enabled: Boolean, var sent: String? = null, var sentAt: Long? = null)

    /** What became of a message shown in the app, until the server knows it: shown, clicked or closed. */
    class Seen(val uid: String, val visitor: String, val id: Int, val did: String, val at: Long, val button: Int? = null)

    var visitor: String = ""
    var email: String? = null // SHA-256, to notice another person
    var phone: String? = null
    var lastEvent: Long? = null
    var openedUrl: String? = null
    var queue: List<Event> = emptyList()
    var device: Device? = null
    var muted = false // they turned the notifications off in the app: the phone still allows them
    var seen: List<Seen> = emptyList()

    fun write(): String = JSONObject().apply {
        put("visitor", visitor)
        putOpt("email", email)
        putOpt("phone", phone)
        putOpt("lastEvent", lastEvent)
        putOpt("openedUrl", openedUrl)
        put("queue", JSONArray().also { list ->
            queue.forEach { list.put(JSONObject().put("visitor", it.visitor).put("id", it.id).put("at", it.at).put("json", it.json)) }
        })
        if (seen.isNotEmpty()) {
            put("seen", JSONArray().also { list ->
                seen.forEach { list.put(JSONObject().put("uid", it.uid).put("visitor", it.visitor).put("id", it.id).put("did", it.did).put("at", it.at).putOpt("button", it.button)) }
            })
        }
        if (muted) put("muted", true)
        device?.let {
            put("device", JSONObject().put("kind", it.kind).put("id", it.id).put("enabled", it.enabled).putOpt("sent", it.sent).putOpt("sentAt", it.sentAt))
        }
    }.toString()

    companion object {
        fun read(text: String?): Saved? {
            val json = Json.read(text) ?: return null
            return try {
                Saved().apply {
                    visitor = json.getString("visitor")
                    email = json.text("email")
                    phone = json.text("phone")
                    lastEvent = json.number("lastEvent")
                    openedUrl = json.text("openedUrl")
                    val list = json.getJSONArray("queue")
                    queue = List(list.length()) { i -> list.getJSONObject(i).let { Event(it.getString("visitor"), it.getString("id"), it.getLong("at"), it.getString("json")) } }
                    val told = json.optJSONArray("seen") // missing in what the older versions kept
                    seen = List(told?.length() ?: 0) { i ->
                        told!!.getJSONObject(i).let { Seen(it.getString("uid"), it.getString("visitor"), it.getInt("id"), it.getString("did"), it.getLong("at"), it.number("button")?.toInt()) }
                    }
                    muted = json.optBoolean("muted")
                    device = json.optJSONObject("device")?.let { Device(it.getString("kind"), it.getString("id"), it.getBoolean("enabled"), it.text("sent"), it.number("sentAt")) }
                }
            } catch (_: Exception) {
                null
            }
        }

        private fun JSONObject.text(key: String): String? = if (has(key)) getString(key) else null
        private fun JSONObject.number(key: String): Long? = if (has(key)) getLong(key) else null
    }
}
