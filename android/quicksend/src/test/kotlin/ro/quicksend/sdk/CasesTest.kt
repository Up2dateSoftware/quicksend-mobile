package ro.quicksend.sdk

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** cases.json: what every mobile SDK does, step by step. */
class CasesTest {
    @Test
    fun everyCase() {
        val cases = JSONObject(file().readText()).getJSONArray("cases")
        assertTrue(cases.length() > 30)
        val broken = (0 until cases.length()).mapNotNull { i ->
            val case = cases.getJSONObject(i)
            try {
                Runner(case).run()
                null
            } catch (e: AssertionError) {
                "${case.getString("name")}, ${e.message}"
            }
        }
        assertEquals("", broken.joinToString("\n"))
    }

    /** In the project it is next to the SDKs (sdk/cases.json); in the published code, at its root. */
    private fun file(): File = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "cases.json") }.first { it.exists() }
}

private class Runner(private val case: JSONObject) {
    private class Request(val path: String, val body: JSONObject, val done: (Answer) -> Unit)

    private val options = case.optJSONObject("start") ?: JSONObject()
    private var step = 0
    private var clock = 1_797_242_400_000L // 2026-12-14T10:00:00Z
    private var saved: String? = null
    private var requests = ArrayDeque<Request>()
    private var looked: Request? = null
    private var ids = emptyList<String>()
    private val visitors = HashMap<String, String>()
    private val uids = HashMap<String, String>()
    private val shows = ArrayDeque<Message>()
    private val heard = ArrayList<QuickSend.Subscriptions>()
    private lateinit var engine: Engine

    private fun open() {
        requests.clear()
        engine = Engine(
            "qstestkey000000000000001", AppInfo("ro.magazin.app", "3.2.0", "ios", "mobile"), options.optString("consent") != "wait", options.optBoolean("test"),
            Saved.read(saved), { clock }, { saved = it?.write() }, { path, body, done -> requests.addLast(Request(path, JSONObject(body), done)) }, {},
            if (options.optBoolean("messages")) { message -> shows.addLast(message) } else null,
        )
    }

    fun run() {
        open()
        val steps = case.getJSONArray("steps")
        for (i in 0 until steps.length()) {
            val item = steps.getJSONObject(i)
            step = i + 1
            when {
                item.has("call") -> repeat(item.optInt("times", 1)) { call(item.getString("call"), item) }
                item.has("advance") -> {
                    clock += item.getLong("advance") * 1000
                    engine.tick()
                }
                item.has("queue") -> equal("queue", item.getInt("queue"), engine.queued)
                item.has("stored") -> equal("stored", item.getBoolean("stored"), saved != null)
                item.has("restart") -> open()
                item.has("answer") -> item.getJSONObject("answer").let {
                    val status = it.getInt("status")
                    looked!!.done(Answer(status, it.optString("body", if (status == 200) "{\"accepted\":1,\"refused\":[]}" else ""), if (it.has("retryAfter")) it.getDouble("retryAfter") else null))
                }
                item.has("shows") -> shows(item.optJSONObject("shows"))
                item.has("heard") -> heard(item.optJSONObject("heard"))
                item.has("sent") -> sent(item.optJSONObject("sent"))
                else -> throw AssertionError("step $step: unknown")
            }
        }
    }

    private fun call(name: String, item: JSONObject) {
        val args = item.optJSONObject("args") ?: JSONObject()
        fun text(key: String): String? = if (args.has(key)) args.getString(key) else null
        val properties = map(args.optJSONObject("properties") ?: JSONObject()).mapValues { (_, v) ->
            if (v is String && v.startsWith("REPEAT:")) "a".repeat(v.drop(7).toInt()) else v
        }
        when (name) {
            "track" -> engine.track(text("name") ?: "", properties)
            "screen" -> engine.screen(text("name") ?: "", properties)
            "identify" -> engine.identify(text("email"), text("phone"))
            "reset" -> engine.reset()
            "openedUrl" -> engine.openedUrl(text("url")!!)
            "consent" -> engine.consent(args.getBoolean("given"))
            "flush" -> engine.flush()
            "foreground" -> engine.foreground()
            "background" -> engine.background()
            "hold" -> engine.hold(args.getBoolean("on"))
            "shown" -> engine.shown()
            "clicked" -> engine.clicked(args.getInt("button"))
            "closed" -> engine.closed()
            "dropped" -> engine.dropped()
            "setPush" -> engine.setPush(if (args.has("fid")) "fid" else "token", text("fid") ?: text("token")!!, args.optBoolean("enabled", true))
            "subscribe" -> engine.subscribe(who(args)) { heard.add(it) }
            "unsubscribe" -> engine.unsubscribe(who(args)) { heard.add(it) }
            "subscriptions" -> engine.subscriptions(who(args).customer!!) { heard.add(it) }
            "pushOpened" -> equal("returns", if (item.isNull("returns")) null else item.getString("returns"),
                engine.pushOpened(map(args.getJSONObject("data")).mapValues { it.value.toString() }))
            else -> throw AssertionError("step $step: unknown call $name")
        }
    }

    private fun who(args: JSONObject): Subscriber {
        fun text(key: String): String? = if (args.has(key)) args.getString(key) else null
        val channels = args.optJSONArray("channels")
        val customer = args.optJSONObject("customer")?.let { QuickSend.Customer(it.getString("email"), it.getLong("at"), it.getString("signature")) }
        return Subscriber(text("email"), text("phone"), text("first_name"), text("last_name"), List(channels?.length() ?: 0) { channels!!.getString(it) }, text("text"), customer)
    }

    private fun heard(expected: JSONObject?) {
        val wanted = expected?.let { listOf(listOf(it.getBoolean("ok"), map(it.getJSONObject("channels")), if (it.isNull("whatsapp_url")) null else it.getString("whatsapp_url"), map(it.getJSONObject("errors")))) } ?: emptyList()
        equal("heard", wanted, heard.map { listOf(it.ok, it.channels, it.whatsappUrl, it.errors) })
        heard.clear()
    }

    private fun shows(expected: JSONObject?) {
        if (expected == null) return equal("nothing shown", emptyList<Int>(), shows.map { it.id })
        assertTrue("step $step: nothing was shown", shows.isNotEmpty())
        val message = shows.removeFirst()
        fields(expected, JSONObject().put("id", message.id).put("title", message.title).put("shape", message.shape), "shows")
        equal("one at a time", 0, shows.size)
    }

    private fun sent(expected: JSONObject?) {
        if (expected == null) return equal("nothing sent", emptyList<String>(), requests.map { it.path })
        assertTrue("step $step: nothing was sent", requests.isNotEmpty())
        val request = requests.removeFirst()
        looked = request
        if (expected.has("path")) equal("path", expected.getString("path"), request.path)
        if (expected.has("visitor")) {
            val alias = expected.getString("visitor")
            val actual = request.body.optString("v").ifEmpty { request.body.optString("visitor") }
            assertTrue("step $step: visitor $actual", Regex("^[0-9a-f]{32}$").matches(actual))
            val known = visitors[alias]
            if (known != null) equal("visitor $alias", known, actual) else {
                assertFalse("step $step: $alias is not a new visitor", actual in visitors.values)
                visitors[alias] = actual
            }
        }
        expected.optJSONObject("body")?.let { fields(it, request.body, "body") }
        val told = request.body.optJSONArray("seen") ?: JSONArray()
        val tell = expected.optJSONArray("seen") ?: JSONArray()
        equal("seen", tell.length(), told.length())
        for (i in 0 until tell.length()) {
            val want = JSONObject(tell.getJSONObject(i).toString())
            val alias = want.remove("uid") as String
            val actual = told.getJSONObject(i).getString("uid")
            equal("uid $alias", uids[alias] ?: actual, actual)
            equal("uid $alias is another one", alias, uids.entries.firstOrNull { it.value == actual }?.key ?: alias)
            uids[alias] = actual
            fields(want, told.getJSONObject(i), "seen")
        }
        val events = request.body.optJSONArray("events") ?: return assertFalse("step $step: no events", expected.has("events"))
        val now = (0 until events.length()).map { events.getJSONObject(it).getString("id") }
        equal("different IDs", now.size, now.toSet().size)
        if (expected.optBoolean("same")) equal("the same events", ids, now)
        ids = now
        val wanted = expected.optJSONArray("events")
        val count = if (expected.has("count")) expected.getInt("count") else wanted?.length()
        if (count != null) equal("count", count, events.length())
        for (i in 0 until (wanted?.length() ?: 0)) fields(wanted!!.getJSONObject(i), events.getJSONObject(i), "event ${i + 1}")
    }

    private fun fields(wanted: JSONObject, actual: JSONObject, what: String) {
        for (key in wanted.keys()) {
            val value = wanted.get(key)
            when {
                value == JSONObject.NULL -> assertFalse("step $step: $what has $key", actual.has(key))
                key == "app" -> fields(value as JSONObject, actual.getJSONObject(key), "app")
                else -> equal("$what.$key", plain(value), plain(actual.opt(key)))
            }
        }
    }

    private fun map(json: JSONObject): Map<String, Any?> = json.keys().asSequence().associateWith { json.get(it) }

    private fun plain(value: Any?): Any? = when (value) {
        is JSONObject -> map(value).mapValues { plain(it.value) }
        is JSONArray -> (0 until value.length()).map { plain(value.get(it)) }
        is Number -> value.toDouble()
        else -> value
    }

    private fun equal(what: String, wanted: Any?, actual: Any?) = assertEquals("step $step: $what", wanted, actual)
}
