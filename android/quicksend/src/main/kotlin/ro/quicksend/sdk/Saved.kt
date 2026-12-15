package ro.quicksend.sdk

import org.json.JSONArray
import org.json.JSONObject

/** What stays on the disk between two openings of the app. */
internal class Saved {
    class Event(val visitor: String, val id: String, val at: Long, val json: String)

    /** [sent] is what the server knows about it ([Engine.deviceSignature]). */
    class Device(val kind: String, val id: String, val enabled: Boolean, var sent: String? = null, var sentAt: Long? = null)

    var visitor: String = ""
    var email: String? = null // SHA-256, to notice another person
    var phone: String? = null
    var lastEvent: Long? = null
    var openedUrl: String? = null
    var queue: List<Event> = emptyList()
    var device: Device? = null

    fun write(): String = JSONObject().apply {
        put("visitor", visitor)
        putOpt("email", email)
        putOpt("phone", phone)
        putOpt("lastEvent", lastEvent)
        putOpt("openedUrl", openedUrl)
        put("queue", JSONArray().also { list ->
            queue.forEach { list.put(JSONObject().put("visitor", it.visitor).put("id", it.id).put("at", it.at).put("json", it.json)) }
        })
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
