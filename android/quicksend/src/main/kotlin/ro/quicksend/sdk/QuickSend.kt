package ro.quicksend.sdk

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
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
 * QuickSend in an Android app: the same events as on the site, who the customer is, and the
 * phone's registration for push. Nothing here throws or waits: the work is done on its own thread.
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

    @Volatile
    private var current: Client? = null

    /**
     * Once, in the Application's onCreate.
     *
     * @param key the tracking key, from Setări › Integrare tehnică și API.
     * @param test the events don't count in the reports, and the refusals are written to Logcat.
     * @param appId the application ID, as it is in Setări; the app's own when left out.
     */
    @JvmStatic
    @JvmOverloads
    public fun start(context: Context, key: String, consent: Consent = Consent.GIVEN, test: Boolean = false, appId: String? = null, version: String? = null, server: String = "https://quicksend.ro") {
        synchronized(this) {
            if (current != null) return
            val application = context.applicationContext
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
     * A notification was opened: the click is counted. Gives the link to show in the app, or null
     * when the notification isn't from QuickSend.
     */
    @JvmStatic
    public fun pushOpened(data: Map<String, String>): String? = client()?.ask { it.pushOpened(data) }

    /** The same, with the extras of the intent that opened the app. */
    @JvmStatic
    public fun pushOpened(extras: Bundle?): String? =
        if (extras == null) null else pushOpened(listOf("qs_id", "qs_url", "url").mapNotNull { key -> extras.getString(key)?.let { key to it } }.toMap())

    /** Sends what waits now. The SDK does it by itself; useful in tests. */
    @JvmStatic
    public fun flush() { run { it.flush() } }

    private fun client(): Client? = current ?: null.also { Log.e("QuickSend", "Apelează întâi QuickSend.start(context, key).") }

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
        if (started++ == 0) client.run { it.flush() }
    }

    override fun onActivityStopped(activity: Activity) {
        started = maxOf(0, started - 1)
        if (started == 0 && !activity.isChangingConfigurations) client.run { it.flush() }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
    override fun onActivityResumed(activity: Activity) {}
    override fun onActivityPaused(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) {}
}

/** The engine with a real clock, disk and network, on its own thread; the requests on another. */
internal class Client(
    key: String, app: AppInfo, consent: Boolean, test: Boolean, private val server: String, private val file: File, private val write: (String) -> Unit,
) {
    private val thread = ScheduledThreadPoolExecutor(1) { Thread(it, "quicksend").apply { isDaemon = true } }
    private val network = Executors.newSingleThreadExecutor { Thread(it, "quicksend-net").apply { isDaemon = true } }
    private lateinit var engine: Engine
    private var timer: ScheduledFuture<*>? = null

    init {
        thread.execute {
            engine = Engine(key, app, consent, test, Saved.read(load()), System::currentTimeMillis, ::save, ::post) { if (test) write(it) }
            arm()
        }
    }

    fun run(work: (Engine) -> Unit) = thread.execute {
        try {
            work(engine)
            arm()
        } catch (e: Exception) {
            write("Eroare: $e") // never the app's problem
        }
    }

    fun <T> ask(work: (Engine) -> T): T = thread.submit(Callable { work(engine).also { arm() } }).get()

    fun close() {
        thread.shutdownNow()
        network.shutdownNow()
    }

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
            write("Nu pot scrie pe disc: $e")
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
