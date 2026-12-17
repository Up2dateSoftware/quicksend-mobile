package ro.quicksend.sdk

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * QuickSend in an Android app: the same events as on the site, who the customer is, the phone's
 * registration for push, and the messages shown in the app. Nothing here throws or waits: the work is
 * done on its own thread. Only the subscriptions have an answer, on the main thread.
 *
 * ```
 * QuickSend.start(this, "CHEIA_DE_TRACKING")
 * QuickSend.screen("Produs", mapOf("product_id" to "755"))
 * QuickSend.track("add_to_cart", mapOf("product_id" to "755", "price" to 49.9, "quantity" to 1))
 * QuickSend.identify(email = "ana@exemplu.ro")
 * ```
 *
 * The tracking key is public; the REST key (sk_live_…) never goes in an app.
 */
public object QuickSend {
    public enum class Consent {
        /** The user agreed, or the app doesn't have to ask. */
        GIVEN,

        /** Nothing is kept or sent until `QuickSend.consent(true)`. */
        WAIT,
    }

    public enum class Channel {
        EMAIL, SMS, WHATSAPP,

        /** This phone's notifications. */
        PUSH,
    }

    /** Whom your own server signed for, as for the loyalty widget: [at] in seconds, [signature] the HMAC-SHA256 of `email|at`. */
    public class Customer(public val email: String, public val at: Long, public val signature: String)

    /**
     * What became of it.
     *
     * @property channels the status of each channel: `subscribed`, `pending` (a link to tap, in an email or an SMS), `open` (WhatsApp,
     * at [whatsappUrl]), `unsubscribed`, `none`, `unavailable`, `refused`, `denied`.
     * @property errors the words to show, by field, in the shop's language; `network` and `server` are the SDK's own.
     */
    public class Subscriptions(public val ok: Boolean, public val channels: Map<String, String> = emptyMap(), public val whatsappUrl: String? = null, public val errors: Map<String, String> = emptyMap())

    /** On the main thread. */
    public fun interface SubscriptionsListener {
        public fun done(said: Subscriptions)
    }

    @Volatile
    private var current: Client? = null
    private var application: Context? = null

    /**
     * Once, in the Application's onCreate.
     *
     * @param key the tracking key, from Settings › Technical setup & API.
     * @param test the events don't count in the reports, and the refusals are written to Logcat.
     * @param appId the application ID, as it is in Settings; the app's own when left out.
     */
    @JvmStatic
    @JvmOverloads
    public fun start(context: Context, key: String, consent: Consent = Consent.GIVEN, test: Boolean = false, appId: String? = null, version: String? = null, server: String = "https://quicksend.ro") {
        synchronized(this) {
            if (current != null) return
            val application = context.applicationContext
            this.application = application
            val installed = version ?: try {
                application.packageManager.getPackageInfo(application.packageName, 0).versionName
            } catch (_: Exception) {
                null
            }
            val tablet = application.resources.configuration.smallestScreenWidthDp >= 600
            val app = AppInfo(appId ?: application.packageName, installed ?: "", "android", if (tablet) "tablet" else "mobile")
            // noBackupFilesDir: the visitor is this phone's, not the next one's.
            val client = Client(key, app, consent == Consent.GIVEN, test, server, File(application.noBackupFilesDir, "quicksend/$key.json")) { Log.i("QuickSend", it) }
            current = client
            (application as? Application)?.registerActivityLifecycleCallbacks(Visible(client))
        }
    }

    /** The answer of the consent window. `false` deletes the visitor and what wasn't sent yet. */
    @JvmStatic
    public fun consent(given: Boolean) { run { it.consent(given) } }

    /** A screen of the app: `screen_view`. */
    @JvmStatic
    @JvmOverloads
    public fun screen(name: String, properties: Map<String, Any?> = emptyMap()) {
        val copy = copy(properties)
        run { it.screen(name, copy) }
    }

    /** An event: the standard ones (product_view, add_to_cart, order…) or one of your own. */
    @JvmStatic
    @JvmOverloads
    public fun track(name: String, properties: Map<String, Any?> = emptyMap()) {
        val copy = copy(properties)
        run { it.track(name, copy) }
    }

    /** Who the customer is, at login or at an order. */
    @JvmStatic
    @JvmOverloads
    public fun identify(email: String? = null, phone: String? = null) { run { it.identify(email, phone) } }

    /** At logout: what follows is someone else's, and so are this phone's notifications. */
    @JvmStatic
    public fun reset() { run { it.reset() } }

    /** A link opened the app: a visit starts, with the source in its UTM. */
    @JvmStatic
    public fun openedUrl(url: String) { run { it.openedUrl(url) } }

    /** The phone's Firebase Installation ID (`onRegistered`), and whether the user allows notifications. */
    @JvmStatic
    @JvmOverloads
    public fun setPush(fid: String, enabled: Boolean = true) { run { it.setPush("fid", fid, enabled) } }

    /** The old Firebase registration token, for apps that still use it. */
    @JvmStatic
    @JvmOverloads
    public fun setPushToken(token: String, enabled: Boolean = true) { run { it.setPush("token", token, enabled) } }

    /**
     * Somebody subscribes, from a screen of the app. The email may ask for a click, an SMS always does, and for WhatsApp the chat
     * opens with the word already written ([open] = false leaves `whatsappUrl` to you).
     *
     * @param text what they read and agreed to, kept as the proof.
     */
    @JvmStatic
    @JvmOverloads
    public fun subscribe(
        channels: List<Channel>, email: String? = null, phone: String? = null, firstName: String? = null, lastName: String? = null, text: String? = null,
        customer: Customer? = null, open: Boolean = true, done: SubscriptionsListener? = null,
    ) {
        val who = Subscriber(email, phone, firstName, lastName, channels.map { it.name.lowercase(java.util.Locale.ROOT) }, text, customer)
        run { engine ->
            engine.subscribe(who) { said ->
                main.post {
                    if (open && said.whatsappUrl != null) application?.let { MessagePresenter.open(it, said.whatsappUrl) }
                    done?.done(said)
                }
            }
        }
    }

    /** Somebody leaves, at once: from the [channels] named, or from all of the email or the phone given. */
    @JvmStatic
    @JvmOverloads
    public fun unsubscribe(email: String? = null, phone: String? = null, channels: List<Channel> = emptyList(), customer: Customer? = null, done: SubscriptionsListener? = null) {
        val who = Subscriber(email, phone, channels = channels.map { it.name.lowercase(java.util.Locale.ROOT) }, customer = customer)
        run { engine -> engine.unsubscribe(who) { said -> main.post { done?.done(said) } } }
    }

    /** What the customer your server signed for is subscribed to, for a screen of preferences. */
    @JvmStatic
    public fun subscriptions(customer: Customer, done: SubscriptionsListener) {
        run { engine -> engine.subscriptions(customer) { said -> main.post { done.done(said) } } }
    }

    private val main: Handler by lazy { Handler(Looper.getMainLooper()) }

    /**
     * A notification was opened: the click is counted. Gives the link to show in the app, or null
     * when the notification isn't from QuickSend.
     */
    @JvmStatic
    public fun pushOpened(data: Map<String, String>): String? = client()?.ask { it.pushOpened(data) }

    /** The same, with the extras of the intent that opened the app. */
    @JvmStatic
    public fun pushOpened(extras: Bundle?): String? =
        if (extras == null) null else pushOpened(listOf("qs_id", "qs_url", "url").mapNotNull { key -> extras.getString(key)?.let { key to it } }.toMap())

    /** Where a message's button leads, in [setMessageLinkListener]. */
    public fun interface MessageLinkListener {
        /** Open the screen for it and return true; with false, Android opens the link. On the main thread. */
        public fun open(url: String): Boolean
    }

    @Volatile
    internal var messageLinks: MessageLinkListener? = null

    /**
     * For the links of the messages shown in the app. Without it, Android opens them: the browser for a
     * page, the app again for its own address (magazin://…).
     */
    @JvmStatic
    public fun setMessageLinkListener(listener: MessageLinkListener?) { messageLinks = listener }

    /** While the customer pays or films, for example: what would show waits for `holdMessages(false)`. */
    @JvmStatic
    public fun holdMessages(on: Boolean) { run { it.hold(on) } }

    /** Sends what waits now. The SDK does it by itself; useful in tests. */
    @JvmStatic
    public fun flush() { run { it.flush() } }

    private fun client(): Client? = current ?: null.also { Log.e("QuickSend", "Call QuickSend.start(context, key) first.") }

    private fun run(work: (Engine) -> Unit) { client()?.run(work) }

    /** Copied on the caller's thread: the app may change its objects later. */
    private fun copy(value: Map<String, Any?>): Map<String, Any?> = value.mapValues { deep(it.value) }

    private fun deep(value: Any?): Any? = when (value) {
        is Map<*, *> -> value.entries.associate { it.key to deep(it.value) }
        is Iterable<*> -> value.map { deep(it) }
        is Array<*> -> value.map { deep(it) }
        else -> value
    }
}

/** The app goes to the background or comes back: what waits leaves now. */
private class Visible(private val client: Client) : Application.ActivityLifecycleCallbacks {
    private var started = 0

    override fun onActivityStarted(activity: Activity) {
        if (started++ == 0) {
            client.run {
                it.flush()
                it.foreground()
            }
        }
    }

    override fun onActivityStopped(activity: Activity) {
        started = maxOf(0, started - 1)
        if (started == 0 && !activity.isChangingConfigurations) {
            client.run {
                it.background()
                it.flush()
            }
        }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
    override fun onActivityResumed(activity: Activity) = client.presenter.resumed(activity)
    override fun onActivityPaused(activity: Activity) = client.presenter.paused(activity)
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) = client.presenter.destroyed(activity)
}

/** The engine with a real clock, disk and network, on its own thread; the requests on another. */
internal class Client(
    key: String, app: AppInfo, consent: Boolean, test: Boolean, private val server: String, private val file: File,
    /** Off in the tests, which have no screen. */
    messages: Boolean = true,
    private val write: (String) -> Unit,
) {
    private val thread = ScheduledThreadPoolExecutor(1) { Thread(it, "quicksend").apply { isDaemon = true } }
    private val network = Executors.newSingleThreadExecutor { Thread(it, "quicksend-net").apply { isDaemon = true } }
    private lateinit var engine: Engine
    private var timer: ScheduledFuture<*>? = null
    val presenter: MessagePresenter by lazy {
        MessagePresenter(network) { context, url -> if (QuickSend.messageLinks?.open(url) != true) MessagePresenter.open(context, url) }
    }

    init {
        thread.execute {
            engine = Engine(key, app, consent, test, Saved.read(load()), System::currentTimeMillis, ::save, ::post, { if (test) write(it) }, if (messages) ::show else null)
            arm()
        }
    }

    fun run(work: (Engine) -> Unit) = thread.execute {
        try {
            work(engine)
            arm()
        } catch (e: Exception) {
            write("Error: $e") // never the app's problem
        }
    }

    fun <T> ask(work: (Engine) -> T): T = thread.submit(Callable { work(engine).also { arm() } }).get()

    fun close() {
        thread.shutdownNow()
        network.shutdownNow()
    }

    /** A message's turn came: it is drawn on the main thread, and what becomes of it comes back here. */
    private fun show(message: Message) = presenter.show(message, MessagePresenter.Answers(
        shown = { run { it.shown() } }, clicked = { button -> run { it.clicked(button) } }, closed = { run { it.closed() } }, dropped = { run { it.dropped() } },
    ))

    private fun arm() {
        timer?.cancel(false)
        val wake = engine.nextWake
        timer = if (wake == null) null else thread.schedule({ run { it.tick() } }, maxOf(0, wake - System.currentTimeMillis()) + 5, TimeUnit.MILLISECONDS)
    }

    private fun load(): String? = try {
        if (file.exists()) file.readText() else null
    } catch (_: IOException) {
        null
    }

    private fun save(saved: Saved?) {
        try {
            if (saved == null) {
                file.delete()
                return
            }
            file.parentFile?.mkdirs()
            val next = File(file.path + ".tmp")
            next.writeText(saved.write())
            if (!next.renameTo(file)) next.delete()
        } catch (e: IOException) {
            write("Can’t write to disk: $e")
        }
    }

    private fun post(path: String, body: String, done: (Answer) -> Unit) {
        network.execute {
            val answer = request(path, body)
            run { done(answer) }
        }
    }

    private fun request(path: String, body: String): Answer {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(server + path).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15_000
                readTimeout = 15_000
                doOutput = true
                useCaches = false
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
            }
            connection.outputStream.use { it.write(body.toByteArray()) }
            val status = connection.responseCode
            val stream = if (status < 400) connection.inputStream else connection.errorStream
            Answer(status, stream?.use { it.readBytes().toString(Charsets.UTF_8) }, connection.getHeaderField("Retry-After")?.toDoubleOrNull())
        } catch (_: Exception) {
            Answer(0)
        } finally {
            connection?.disconnect()
        }
    }
}
