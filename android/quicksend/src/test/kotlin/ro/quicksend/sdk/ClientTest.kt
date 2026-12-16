package ro.quicksend.sdk

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The client around the engine: a real server, a real file, the timer. */
class ClientTest {
    @get:Rule
    val folder = TemporaryFolder()

    private class Seen(val path: String, val method: String, val type: String?, val body: JSONObject)

    private val seen = CopyOnWriteArrayList<Seen>()
    private val open = ArrayList<Client>()
    private var status = 200
    private lateinit var server: HttpServer
    private val file: File get() = File(folder.root, "quicksend/cheie.json")

    @Before
    fun listen() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            seen.add(Seen(exchange.requestURI.path, exchange.requestMethod, exchange.requestHeaders.getFirst("Content-Type"), JSONObject(exchange.requestBody.readBytes().toString(Charsets.UTF_8))))
            val answer = "{\"accepted\":1,\"refused\":[]}".toByteArray()
            exchange.sendResponseHeaders(status, answer.size.toLong())
            exchange.responseBody.use { it.write(answer) }
        }
        server.start()
    }

    @After
    fun stop() {
        open.forEach { it.close() }
        server.stop(0)
    }

    private fun client() = Client("cheie", AppInfo("ro.magazin.app", "3.2.0", "android", "mobile"), true, false, "http://127.0.0.1:${server.address.port}", file) {}.also { open.add(it) }

    private fun until(what: String, check: () -> Boolean) {
        val end = System.currentTimeMillis() + 5000
        while (!check()) {
            assertTrue("timp depășit: $what", System.currentTimeMillis() < end)
            Thread.sleep(20)
        }
    }

    @Test
    fun anOrderReachesTheServerAndLeavesTheDisk() {
        val client = client()
        client.run { it.track("order", mapOf("order_id" to "1001", "total" to 250, "items" to listOf(mapOf("product_id" to "7", "name" to "Șosete „calde”\n")))) }
        until("cererea") { seen.size == 1 }
        until("coada goală") { client.ask { it.queued } == 0 }
        val request = seen[0]
        assertEquals("/t/cheie/app", request.path)
        assertEquals("POST", request.method)
        assertEquals("application/json", request.type)
        val event = request.body.getJSONArray("events").getJSONObject(0)
        assertEquals("order", event.getString("e"))
        assertEquals("Șosete „calde”\n", event.getJSONObject("p").getJSONArray("items").getJSONObject(0).getString("name"))
        assertEquals(0, Saved.read(file.readText())!!.queue.size)
    }

    @Test
    fun whoKeepsTappingIsSeenInAboutThreeSeconds() {
        val client = client()
        val start = System.currentTimeMillis()
        while (seen.isEmpty()) {
            assertTrue("timp depășit", System.currentTimeMillis() - start < 5000)
            client.run { it.track("product_view", mapOf("product_id" to "7")) }
            Thread.sleep(400)
        }
        assertTrue(System.currentTimeMillis() - start > 2500)
        assertTrue(seen[0].body.getJSONArray("events").length() > 3)
    }

    @Test
    fun theQueueSurvivesTheAppAndTheVisitorStays() {
        status = 403
        val first = client()
        first.run { it.track("order", mapOf("order_id" to "1", "total" to 10)) }
        until("refuzul") { seen.size == 1 }
        assertEquals(1, first.ask { it.queued })
        first.close()

        status = 200
        val second = client()
        until("a doua oară") { seen.size == 2 }
        assertEquals(seen[0].body.getString("v"), seen[1].body.getString("v"))
        second.ask { it.consent(false) }
        assertFalse(file.exists())
    }

    @Test
    fun withoutAServerTheEventsWait() {
        server.stop(0)
        val client = client()
        client.run { it.track("order", mapOf("order_id" to "1", "total" to 10)) }
        Thread.sleep(300)
        assertEquals(1, client.ask { it.queued })
        assertTrue(client.ask { it.nextWake }!! > System.currentTimeMillis() + 3000)
    }

    /**
     * Against a running QuickSend: QUICKSEND_URL, QUICKSEND_KEY and QUICKSEND_EMAIL (a contact's), with
     * ro.magazin.app among the account's apps.
     */
    @Test
    fun aRealServerTakesEverything() {
        val url = System.getenv("QUICKSEND_URL")
        val key = System.getenv("QUICKSEND_KEY")
        val email = System.getenv("QUICKSEND_EMAIL")
        assumeTrue("Without QUICKSEND_URL, QUICKSEND_KEY and QUICKSEND_EMAIL", url != null && key != null && email != null)
        val client = Client(key, AppInfo("ro.magazin.app", "3.2.0", "android", "mobile"), true, false, url, file) {}.also { open.add(it) }
        client.run { it.screen("Produs", mapOf("product_id" to "755")) }
        client.run { it.track("add_to_cart", mapOf("product_id" to "755", "name" to "Șosete calde", "price" to 49.9, "quantity" to 2)) }
        client.run { it.identify(email, null) }
        client.run { it.setPush("fid", "fid-kotlin-" + System.nanoTime(), true) }
        until("totul trimis") { client.ask { it.queued == 0 && !it.busy && it.nextWake == null } }
    }

    @Test
    fun propertiesThatCantBeJsonDontStopTheApp() {
        val client = client()
        client.run { it.track("nota", mapOf("cand" to java.util.Date(), "ok" to 1)) }
        client.run { it.track("nota", mapOf("numar" to Double.NaN)) }
        assertEquals(0, client.ask { it.queued })
    }
}
