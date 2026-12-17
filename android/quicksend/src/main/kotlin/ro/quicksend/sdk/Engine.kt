package ro.quicksend.sdk

import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/** The app the events come from. */
internal class AppInfo(val id: String, val version: String, val platform: String, val device: String)

/** What the server said; status 0 is no network, [retryAfter] is in seconds. */
internal class Answer(val status: Int, val body: String? = null, val retryAfter: Double? = null)

/** Who comes in or leaves, and on what: email, sms, whatsapp, push. [text] is what they read and agreed to. */
internal class Subscriber(
    val email: String? = null, val phone: String? = null, val firstName: String? = null, val lastName: String? = null,
    val channels: List<String> = emptyList(), val text: String? = null, val customer: QuickSend.Customer? = null,
)

/**
 * The rules of the SDK (quicksend.ro/docs/api#aplicatii), the same on every platform
 * (cases.json): the queue, the visitor, the batches and their retries. No threads, clock, disk or
 * network of its own: [QuickSend] gives them, and calls it from one thread only.
 */
internal class Engine(
    private val key: String,
    private val app: AppInfo,
    consent: Boolean,
    private val test: Boolean,
    saved: Saved?,
    private val now: () -> Long,
    private val save: (Saved?) -> Unit,
    private val send: (path: String, body: String, done: (Answer) -> Unit) -> Unit,
    private val log: (String) -> Unit,
    /** Null: the app shows no messages. */
    show: ((Message) -> Unit)? = null,
) {
    private sealed class Call {
        class Event(val name: String, val properties: String?, val screen: String) : Call()
        class Identify(val email: String?, val phone: String?) : Call()
        object Reset : Call()
        class Opened(val url: String) : Call()
        class Push(val kind: String, val id: String, val enabled: Boolean) : Call()
    }

    private var state = saved ?: Saved()
    private var waiting = !consent // the calls stay in memory
    private var refused = false
    private val held = ArrayDeque<Pair<Long, Call>>()

    private var inFlight = false
    private var halted = false // the server doesn't know the app or the key: until the next start
    private var hurry = state.queue.isNotEmpty()
    private var flushAt = 0L
    private var retryAt = 0L
    private var failures = 0

    private var deviceInFlight = false
    private var deviceHalted = false
    private var deviceRetryAt = 0L
    private var deviceFailures = 0

    private val messages = show?.let { Messages(it) }
    private var active = false // the app is in front
    private var away: Long? = null // since when it isn't
    private var asking = false
    private var askHalted = false
    private var asked: Pair<Long, String>? = null // when, and for whom
    private var ttl = 0L
    private var askRetryAt = 0L
    private var askFailures = 0
    private var showingUid = ""
    private var telling = false
    private var tellHalted = false
    private var tellRetryAt = 0L
    private var tellFailures = 0
    private var changing = 0 // the subscriptions on their way

    init {
        work()
    }

    val queued: Int get() = state.queue.size

    /** A request is on its way. */
    val busy: Boolean get() = inFlight || deviceInFlight || telling || changing > 0

    // What the app says

    fun track(name: String, properties: Map<String, Any?>) {
        if (name == "identify" || !NAME.matches(name)) {
            return log("“$name” can’t be an event’s name: lowercase letters, digits and “_”, starting with a letter.")
        }
        var json: String? = null
        if (properties.isNotEmpty()) {
            json = Json.write(properties) ?: return log("The properties of “$name” can’t be written as JSON.")
            if (json.length > MAX_PROPERTIES) return log("The properties of “$name” have more than 8,000 characters.")
        }
        take(Call.Event(name, json, if (name == "screen_view") properties["screen"] as? String ?: "" else ""))
    }

    fun screen(name: String, properties: Map<String, Any?>) = track("screen_view", properties + ("screen" to name))

    fun identify(email: String?, phone: String?) {
        val e = email.filled()
        val p = phone.filled()
        if (e != null || p != null) take(Call.Identify(e, p))
    }

    fun reset() = take(Call.Reset)

    fun openedUrl(url: String) = take(Call.Opened(url))

    fun setPush(kind: String, id: String, enabled: Boolean) {
        if (id.isNotEmpty()) take(Call.Push(kind, id, enabled))
    }

    fun subscribe(who: Subscriber, done: (QuickSend.Subscriptions) -> Unit) = change("subscribe", who, done)

    fun unsubscribe(who: Subscriber, done: (QuickSend.Subscriptions) -> Unit) = change("unsubscribe", who, done)

    /** What the customer the shop's server signed for is subscribed to. */
    fun subscriptions(customer: QuickSend.Customer, done: (QuickSend.Subscriptions) -> Unit) = change("state", Subscriber(customer = customer), done)

    /** Asked for at once and never again by itself: somebody looks at the screen and waits for the answer. */
    private fun change(action: String, who: Subscriber, done: (QuickSend.Subscriptions) -> Unit) {
        val others = who.channels.filter { it != "push" }
        val push = if ("push" in who.channels) mapOf("push" to mute(action == "unsubscribe")) else emptyMap()
        if (who.channels.isNotEmpty() && others.isEmpty()) return done(QuickSend.Subscriptions(true, push))
        val email = who.email.filled()
        val phone = who.phone.filled()
        val body = mapOf(
            "key" to key, "app_id" to app.id, "email" to email, "phone" to phone, "first_name" to who.firstName.filled(), "last_name" to who.lastName.filled(),
            "channels" to others.ifEmpty { null }, "text" to who.text.filled(),
            "customer" to who.customer?.let { mapOf("email" to it.email, "at" to it.at, "signature" to it.signature) },
        ).filterValues { it != null }
        changing++
        send("/api/app/subscriptions/$action", Json.write(body) ?: "{}") { answer ->
            changing--
            val said = read(answer)
            if (said.ok && action == "subscribe") {
                identify(email.takeIf { "email" in others }, phone.takeIf { "sms" in others || "whatsapp" in others })
            }
            said.errors["server"]?.let { log("The subscription wasn’t taken ($it).") }
            done(QuickSend.Subscriptions(said.ok, said.channels + push, said.whatsappUrl, said.errors))
        }
    }

    /** The notifications of this phone, which only the app can turn off without its settings. */
    private fun mute(muted: Boolean): String {
        state.muted = muted
        if (state.device != null) {
            save(state)
            work()
        }
        val device = state.device
        return if (muted) "unsubscribed" else if (device == null) "unavailable" else if (device.enabled) "subscribed" else "denied"
    }

    private fun read(answer: Answer): QuickSend.Subscriptions {
        val reply = Json.read(answer.body)
        val channels = reply?.optJSONObject("channels")
        if (answer.status == 200 && channels != null) {
            val of = channels.keys().asSequence().mapNotNull { name -> channels.optJSONObject(name)?.let { name to it } }.toMap()
            return QuickSend.Subscriptions(true, of.mapValues { it.value.optString("status") }, of.values.firstNotNullOfOrNull { it.optString("url").filled() })
        }
        val wrong = reply?.optJSONObject("errors")
        val errors = wrong?.keys()?.asSequence()?.associateWith { wrong.optString(it) }.orEmpty()
        return QuickSend.Subscriptions(false, errors = errors.ifEmpty { if (answer.status == 0) mapOf("network" to "No internet connection.") else mapOf("server" to "HTTP ${answer.status}") })
    }

    /** Counts the click and gives the link of the notification; null when it isn't one of ours. */
    fun pushOpened(data: Map<String, String>): String? {
        val id = data["qs_id"]?.takeIf { PUSH_ID.matches(it) } ?: return null
        send("/push/c/$id", "{}") {}
        val link = data["qs_url"].filled() ?: data["url"].filled()
        if (link != null) openedUrl(link)
        return link
    }

    fun consent(given: Boolean) {
        val calls = held.toList()
        held.clear()
        waiting = false
        refused = !given
        messages?.unload(keepMoments = given)
        if (given) {
            calls.forEach { (at, call) -> perform(call, at) }
            return work()
        }
        // Only the phone's registration stays, tied to nobody: the notifications have their own permission.
        val push = calls.mapNotNull { it.second as? Call.Push }.lastOrNull()
        val device = push?.let { Saved.Device(it.kind, it.id, it.enabled) } ?: state.device
        val muted = state.muted
        state = Saved()
        state.device = device
        state.muted = muted && device != null
        hurry = false
        flushAt = 0
        retryAt = 0
        failures = 0
        if (device != null) state.visitor = newVisitor()
        save(if (device == null) null else state)
        work()
    }

    /** Sends what waits now, even after a failure. */
    fun flush() {
        hurry = state.queue.isNotEmpty()
        retryAt = 0
        deviceRetryAt = 0
        askRetryAt = 0
        tellRetryAt = 0
        work()
    }

    /** The moment when there is something to do (milliseconds), for the timer. */
    val nextWake: Long?
        get() = listOfNotNull(
            if (!waiting && !refused && !inFlight && !halted && state.queue.isNotEmpty()) maxOf(if (hurry) 0 else flushAt, retryAt) else null,
            if (!waiting && !deviceInFlight && !deviceHalted && deviceDue) deviceRetryAt else null,
            if (canTell) tellRetryAt else null,
            if (canAsk) maxOf(askRetryAt, askDue) else null,
            messages?.wake,
        ).minOrNull()

    fun tick() {
        messages?.tick(now())
        work()
    }

    // The messages in the app

    /** The app is in front. The first time, and after half an hour away, it was opened. */
    fun foreground() {
        if (messages == null || active) return
        active = true
        if (away.let { it == null || now() - it >= VISIT_GAP }) {
            // What shows now is decided by what the server says now.
            if (canAsk && now() >= askDue) messages.unload(keepMoments = false)
            messages.happened("open", "", now())
        }
        work()
    }

    fun background() {
        if (!active) return
        active = false
        away = now()
        messages?.background()
    }

    /** While the customer pays, for example: what would show waits. */
    fun hold(on: Boolean) {
        messages?.held = on
        tick()
    }

    fun shown() {
        val message = messages?.showing ?: return
        messages.shown(now())
        showingUid = UUID.randomUUID().toString()
        tell(message.id, "shown")
    }

    fun clicked(button: Int) {
        val message = messages?.showing ?: return
        messages.gone(clicked = true)
        // The page or the screen it leads to is a visit that started here.
        message.buttons.firstOrNull { it.number == button && it.action == "link" }?.url?.let { openedUrl(it) }
        tell(message.id, "clicked", button)
    }

    fun closed() {
        val message = messages?.showing ?: return
        messages.gone(clicked = false)
        tell(message.id, "closed")
    }

    /** It could not be shown: nothing to tell, it waits for its next moment. */
    fun dropped() {
        messages?.gone(clicked = false)
    }

    private fun tell(id: Int, did: String, button: Int? = null) {
        if (refused) return
        state.seen = (state.seen + Saved.Seen(showingUid, state.visitor, id, did, now(), button)).takeLast(MAX_SEEN)
        save(state)
        work()
    }

    /** Whom the messages are for: another person, or this one once they said who they are, has others. */
    private val whom: String get() = "${state.visitor}|${state.email ?: ""}|${state.phone ?: ""}"

    private val askDue: Long get() = asked?.let { (at, about) -> if (about == whom) at + ttl else 0 } ?: 0

    /** What was shown is told first, and who they are too: the answer depends on both. */
    private val canAsk: Boolean
        get() = messages != null && active && !waiting && !refused && !asking && !askHalted && state.seen.isEmpty() && state.queue.none { "\"e\":\"identify\"" in it.json }

    private fun ask() {
        val time = now()
        if (!canAsk || time < askRetryAt || time < askDue) return
        if (state.visitor.isEmpty()) {
            state.visitor = newVisitor()
            save(state)
        }
        val about = whom
        if (asked.let { it != null && it.second != about }) messages?.unload(keepMoments = true)
        asking = true
        send("/api/app/messages", Json.write(phone(state.visitor)) ?: "{}") { askAnswered(it, about) }
    }

    private fun askAnswered(answer: Answer, about: String) {
        asking = false
        val reply = Json.read(answer.body)
        val list = reply?.optJSONArray("messages")
        when {
            answer.status == 200 && list != null -> {
                askFailures = 0
                askRetryAt = 0
                // Someone else took the phone meanwhile: theirs are asked for now.
                if (about == whom && !refused) {
                    asked = now() to about
                    ttl = maxOf(60, reply.optLong("ttl", 900)) * 1000
                    messages?.load((0 until list.length()).mapNotNull { i -> list.optJSONObject(i)?.let { Message.read(it, now()) } }, now())
                }
            }
            answer.status in UNREADABLE || answer.status == 403 || answer.status == 404 -> {
                askHalted = true
                log("The in-app messages couldn’t be asked for (${answer.status}).")
            }
            else -> {
                askRetryAt = now() + delay(askFailures, answer.retryAfter)
                askFailures++
            }
        }
        work()
    }

    private val canTell: Boolean get() = !waiting && !telling && !tellHalted && state.seen.isNotEmpty()

    private fun sendSeen() {
        val time = now()
        if (!canTell || time < tellRetryAt) return
        val fresh = state.seen.filter { time - it.at <= KEEP_FOR }
        // A request is one visitor's.
        val visitor = fresh.firstOrNull()?.visitor
        if (visitor == null) {
            state.seen = emptyList()
            return save(state)
        }
        val batch = fresh.take(BATCH_EVENTS).takeWhile { it.visitor == visitor }
        telling = true
        val seen = batch.map { mapOf("uid" to it.uid, "id" to it.id, "did" to it.did, "at" to time(it.at)) + (it.button?.let { button -> mapOf("button" to button) } ?: emptyMap()) }
        send("/api/app/messages/seen", Json.write(phone(visitor) + ("seen" to seen)) ?: "{}") { told(it, batch) }
    }

    private fun told(answer: Answer, batch: List<Saved.Seen>) {
        telling = false
        when {
            (answer.status == 200 && Json.read(answer.body)?.has("ok") == true) || answer.status in UNREADABLE -> {
                tellFailures = 0
                tellRetryAt = 0
                state.seen = state.seen.filter { it !in batch }
                if (!refused) save(state)
            }
            answer.status == 403 || answer.status == 404 -> tellHalted = true
            else -> {
                tellRetryAt = now() + delay(tellFailures, answer.retryAfter)
                tellFailures++
            }
        }
        work()
    }

    private fun phone(visitor: String): Map<String, Any?> =
        mapOf("key" to key, "app_id" to app.id, "app_version" to app.version, "platform" to app.platform, "visitor" to visitor, "test" to test, "sdk" to SDK)

    // The calls

    private fun take(call: Call) {
        if (waiting) {
            held.addLast(now() to call)
            if (held.size > MAX_EVENTS) held.removeFirst()
            return
        }
        if (refused && call !is Call.Push) return
        perform(call, now())
        work()
    }

    private fun perform(call: Call, at: Long) {
        when (call) {
            is Call.Event -> {
                add(call.name, call.properties, emptyList(), at)
                if (call.name == "order") hurry = true
                if (call.name == "screen_view") messages?.happened("screen", call.screen, now()) else messages?.happened("event", call.name, now())
            }
            is Call.Identify -> {
                val e = call.email?.let { hash(it.lowercase(Locale.ROOT)) }
                val p = call.phone?.let { hash(it.filter(Char::isDigit).takeLast(9)) }
                // A visitor is one contact: someone else on this phone is another visitor.
                if ((e != null && state.email != null && e != state.email) || (p != null && state.phone != null && p != state.phone)) newPerson()
                state.email = e ?: state.email
                state.phone = p ?: state.phone
                add("identify", null, listOfNotNull(call.email?.let { "email" to it }, call.phone?.let { "phone" to it }), at)
                hurry = true
            }
            is Call.Reset -> {
                newPerson()
                save(state)
            }
            is Call.Opened -> {
                state.openedUrl = call.url.take(2000)
                save(state)
            }
            is Call.Push -> {
                val old = state.device
                if (old?.id != call.id) deviceHalted = false
                state.device = Saved.Device(call.kind, call.id, call.enabled, old?.sent, old?.sentAt)
                if (state.visitor.isEmpty()) state.visitor = newVisitor()
                save(state)
            }
        }
    }

    private fun add(name: String, properties: String?, fields: List<Pair<String, String>>, at: Long) {
        if (state.visitor.isEmpty()) state.visitor = newVisitor()
        val id = UUID.randomUUID().toString()
        val json = StringBuilder("{\"id\":\"$id\",\"e\":\"$name\",\"at\":\"${time(at)}\"")
        if (properties != null) json.append(",\"p\":").append(properties)
        fields.forEach { (field, value) -> json.append(",\"$field\":").append(Json.quoted(value)) }
        // identify isn't a visit: the next event starts it.
        if (name != "identify") {
            val url = state.openedUrl
            val last = state.lastEvent
            if (url != null) json.append(",\"u\":").append(Json.quoted(url))
            if (url != null || last == null || at - last >= VISIT_GAP) json.append(",\"start\":true")
            state.openedUrl = null
            state.lastEvent = at
        }
        state.queue = (state.queue + Saved.Event(state.visitor, id, at, json.append('}').toString())).takeLast(MAX_EVENTS)
        // From the first one that waits: those after it don't put the sending off, nor does a clock set back.
        val latest = now() + FLUSH_AFTER
        flushAt = if (state.queue.size == 1) latest else minOf(flushAt, latest)
        save(state)
    }

    private fun newPerson() {
        messages?.unload(keepMoments = true)
        state.visitor = newVisitor()
        state.email = null
        state.phone = null
        state.lastEvent = null
        state.openedUrl = null
    }

    // The sending

    private fun work() {
        sendEvents()
        sendDevice()
        sendSeen()
        ask()
    }

    private fun sendEvents() {
        if (waiting || refused || inFlight || halted || state.queue.isEmpty()) return
        val time = now()
        if (time < retryAt || !(hurry || state.queue.size >= FLUSH_COUNT || time >= flushAt)) return
        val fresh = state.queue.filter { time - it.at <= KEEP_FOR }
        if (fresh.size < state.queue.size) {
            state.queue = fresh
            save(state)
        }
        // A batch is one visitor's.
        val visitor = state.queue.firstOrNull()?.visitor ?: return
        val batch = ArrayList<Saved.Event>()
        var size = 0
        for (event in state.queue.take(BATCH_EVENTS)) {
            size += event.json.toByteArray().size + 1
            if (event.visitor != visitor || (batch.isNotEmpty() && size > BATCH_BYTES)) break
            batch.add(event)
        }
        val about = Json.write(mapOf("id" to app.id, "version" to app.version, "platform" to app.platform, "device" to app.device, "sdk" to SDK))
        hurry = true // until the queue is empty
        inFlight = true
        val ids = batch.map { it.id }.toSet()
        send(
            "/t/$key/app",
            "{\"app\":$about,\"v\":\"$visitor\",\"sent_at\":\"${time(time)}\",\"test\":$test,\"events\":[${batch.joinToString(",") { it.json }}]}",
        ) { eventsAnswered(it, ids) }
    }

    private fun eventsAnswered(answer: Answer, ids: Set<String>) {
        inFlight = false
        val reply = Json.read(answer.body)
        when {
            answer.status == 200 && reply?.has("accepted") == true -> {
                reply.optJSONArray("refused")?.let { list ->
                    for (i in 0 until list.length()) log("Event refused: ${list.optJSONObject(i)?.optString("reason")}")
                }
                done(ids)
            }
            answer.status in UNREADABLE -> {
                log("The server couldn’t read the batch (${answer.status}): its events are lost.")
                done(ids)
            }
            answer.status == 403 || answer.status == 404 -> {
                halted = true
                log(if (answer.status == 403) "The app ${app.id} isn’t in Settings › Technical setup & API." else "The tracking key is wrong or the account is stopped.")
            }
            else -> {
                retryAt = now() + delay(failures, answer.retryAfter)
                failures++
            }
        }
        work()
    }

    private fun done(ids: Set<String>) {
        failures = 0
        retryAt = 0
        val left = state.queue.filter { it.id !in ids }
        if (left.size < state.queue.size) {
            state.queue = left
            save(state)
        }
        hurry = left.isNotEmpty()
    }

    private val deviceSignature: String
        get() = state.device?.let { "${it.kind}:${it.id}|$reachable|${app.version}|${state.visitor}" } ?: ""

    private val reachable: Boolean get() = state.device?.enabled == true && !state.muted

    private val deviceDue: Boolean
        get() = state.device?.let { it.sent != deviceSignature || now() - (it.sentAt ?: 0) >= DEVICE_REFRESH } ?: false

    private fun sendDevice() {
        val device = state.device ?: return
        if (waiting || deviceInFlight || deviceHalted || now() < deviceRetryAt || !deviceDue) return
        val signature = deviceSignature
        deviceInFlight = true
        val body = Json.write(mapOf(
            "key" to key, device.kind to device.id, "platform" to app.platform, "enabled" to reachable,
            "app_id" to app.id, "app_version" to app.version, "visitor" to state.visitor, "test" to test,
        )) ?: "{}"
        send("/api/push/devices", body) { deviceAnswered(it, signature) }
    }

    private fun deviceAnswered(answer: Answer, signature: String) {
        deviceInFlight = false
        when {
            answer.status == 200 && Json.read(answer.body)?.has("ok") == true -> {
                deviceFailures = 0
                deviceRetryAt = 0
                state.device?.let {
                    it.sent = signature
                    it.sentAt = now()
                }
                save(state)
            }
            answer.status in UNREADABLE || answer.status == 403 || answer.status == 404 -> {
                deviceHalted = true
                log("The phone wasn’t registered for push (${answer.status}).")
            }
            else -> {
                deviceRetryAt = now() + delay(deviceFailures, answer.retryAfter)
                deviceFailures++
            }
        }
        work()
    }

    companion object {
        const val SDK = "kotlin/1.4.0"
        const val BATCH_EVENTS = 50
        const val BATCH_BYTES = 240_000
        const val MAX_PROPERTIES = 8000
        const val MAX_EVENTS = 1000
        const val FLUSH_COUNT = 20
        const val FLUSH_AFTER = 3_000L
        const val KEEP_FOR = 7 * 86_400_000L
        const val VISIT_GAP = 30 * 60_000L
        const val DEVICE_REFRESH = 7 * 86_400_000L
        const val MAX_SEEN = 200
        private val RETRIES = longArrayOf(5_000, 30_000, 120_000, 600_000)
        private val UNREADABLE = setOf(400, 413, 422)
        private val NAME = Regex("^[a-z][a-z0-9_]{0,63}$")
        private val PUSH_ID = Regex("^[A-Za-z0-9]{8,64}$")

        private fun delay(failures: Int, retryAfter: Double?): Long =
            maxOf(RETRIES[minOf(failures, RETRIES.size - 1)], (minOf(retryAfter ?: 0.0, 86_400.0) * 1000).toLong())

        private fun newVisitor(): String = UUID.randomUUID().toString().replace("-", "")

        private fun String?.filled(): String? = this?.trim()?.takeIf { it.isNotEmpty() }

        private fun hash(value: String): String =
            MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { String.format(Locale.ROOT, "%02x", it) }

        /** 2026-12-14T10:15:02.120Z */
        fun time(ms: Long): String =
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(ms))
    }
}
