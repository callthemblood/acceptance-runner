package demo

import org.junit.jupiter.api.extension.ExtensionContext
import org.openqa.selenium.HasCapabilities
import org.openqa.selenium.WebDriver
import org.openqa.selenium.WebElement
import org.openqa.selenium.chrome.ChromeOptions
import org.openqa.selenium.json.Json
import org.openqa.selenium.logging.LogType
import org.openqa.selenium.logging.LoggingPreferences
import org.openqa.selenium.support.events.EventFiringDecorator
import org.openqa.selenium.support.events.WebDriverListener
import java.io.File
import java.util.logging.Level

/**
 * Writes down what a test does, how fast pages load and which requests fail, so that Runner can show it and fill in bug reports.
 * Copy this file into your own tests. Outside Runner it does nothing.
 *
 *     val evidence = RunnerEvidence()
 *     val driver = evidence.watch(ChromeDriver(RunnerEvidence.record(ChromeOptions())))
 *     ...
 *     evidence.save(context, driver)   // after each test, before driver.quit()
 */
class RunnerEvidence : WebDriverListener {
    private val steps = mutableListOf<Map<String, Any?>>()
    private val pages = mutableListOf<Map<String, Any?>>()
    private var start = 0L

    fun watch(driver: WebDriver): WebDriver = if (FOLDER == null) driver else EventFiringDecorator<WebDriver>(this).decorate(driver)

    override fun beforeGet(driver: WebDriver, url: String) { start = System.nanoTime() }
    override fun afterGet(driver: WebDriver, url: String) {
        val ms = (System.nanoTime() - start) / 1e6
        step("Open $url", ms); pages += mapOf("url" to url, "ms" to ms)
    }
    override fun beforeClick(element: WebElement) = step("Click ${name(element)}")
    override fun beforeSendKeys(element: WebElement, vararg keys: CharSequence) {
        val hidden = element.getAttribute("type") == "password" || Regex("password|token|secret|pin|card", RegexOption.IGNORE_CASE).containsMatchIn(name(element))
        step("Enter ${if (hidden) "•••" else "\"${keys.joinToString("")}\""} in ${name(element)}")
    }

    private fun step(text: String, ms: Double? = null) { steps += mapOf("text" to text, "ms" to ms) }

    private fun name(element: WebElement): String = try {
        val text = element.text.trim().take(40)
        val id = listOf("data-testid", "aria-label", "name", "id").firstNotNullOfOrNull { element.getAttribute(it)?.ifEmpty { null } }
        if (text.isNotEmpty()) "\"$text\"" else if (id != null) "\"$id\"" else "the ${element.tagName}"
    } catch (_: Exception) { "an element" }

    /** [driver] may be the watched one or the original. */
    fun save(context: ExtensionContext, driver: WebDriver) {
        val folder = FOLDER ?: return
        val events = try {
            driver.manage().logs().get(LogType.PERFORMANCE).mapNotNull { entry -> (JSON.toType<Map<String, Any?>>(entry.message, Json.MAP_TYPE)["message"] as? Map<*, *>) }
        } catch (_: Exception) { emptyList() }
        val requests = mutableMapOf<Any?, Map<*, *>>(); val types = mutableMapOf<Any?, Any?>()
        val failed = mutableListOf<Map<String, Any?>>()
        for (event in events) {
            val params = event["params"] as? Map<*, *> ?: continue
            val id = params["requestId"]
            fun fail(status: Any?, error: Any?) {
                val request = requests[id] ?: return
                if (error != "net::ERR_ABORTED" && types[id] !in setOf("Image", "Font") && !"${request["url"]}".endsWith("/favicon.ico")) failed += mapOf("method" to request["method"], "url" to request["url"], "status" to status, "error" to error)
            }
            when (event["method"]) {
                "Network.requestWillBeSent" -> { requests[id] = params["request"] as Map<*, *>; types[id] = params["type"] }
                "Network.responseReceived" -> (params["response"] as Map<*, *>).let { if ((it["status"] as Number).toInt() >= 400) fail((it["status"] as Number).toInt(), it["statusText"]) }
                "Network.loadingFailed" -> fail(null, params["errorText"])
            }
        }
        val capabilities = (driver as? HasCapabilities)?.capabilities
        fun capability(vararg names: String) = names.firstNotNullOfOrNull { name -> capabilities?.getCapability(name)?.toString()?.ifEmpty { null } }
        // An application on a phone has no browser. The system and the device say more there.
        val phone = capability("appium:platformVersion", "platformVersion")
        val evidence = mapOf(
            "browser" to capabilities?.browserName?.ifEmpty { null }?.let { "${it.replaceFirstChar(Char::uppercase)} ${capabilities.browserVersion.substringBefore('.')}".trim() },
            "platform" to if (phone != null) listOfNotNull("${if ("${capability("platformName")}".equals("ios", ignoreCase = true)) "iOS" else "Android"} $phone", capability("appium:deviceModel", "deviceModel")).joinToString(", ")
                else capabilities?.platformName?.toString()?.lowercase()?.let { if (it == "mac") "macOS" else it.replaceFirstChar(Char::uppercase) },
            "viewport" to runCatching { driver.manage().window().size.let { "${it.width} × ${it.height}" } }.getOrNull(), "url" to runCatching { driver.currentUrl }.getOrNull().takeIf { phone == null || it?.startsWith("http") == true },
            "steps" to steps, "pages" to pages, "failedRequests" to failed, "requests" to mapOf("all" to requests.size, "api" to types.values.count { it == "Fetch" || it == "XHR" }),
        )
        val test = "${context.requiredTestClass.name}.${context.requiredTestMethod.name}"
        File(folder, "${test.hashCode()}-${context.uniqueId.hashCode()}.json").writeText(JSON.toJson(mapOf("test" to test, "evidence" to evidence)))
    }

    companion object {
        private val FOLDER: String? = System.getenv("RUNNER_EVIDENCE_DIR")
        private val JSON = Json()

        /** Asks Chrome to keep a record of its requests. */
        fun record(options: ChromeOptions): ChromeOptions = options.apply {
            if (FOLDER != null) setCapability("goog:loggingPrefs", LoggingPreferences().apply { enable(LogType.PERFORMANCE, Level.ALL) })
        }
    }
}
