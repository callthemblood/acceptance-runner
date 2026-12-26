package dev.runner.mobile

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.nio.file.Files
import kotlin.io.path.deleteIfExists
import kotlin.io.path.readText
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * A phone, an emulator or a simulator. [name] is what the user sees and what runner.yaml holds. [id] is what `adb` and Appium call it;
 * an Android emulator that is off has only the name of its virtual device there.
 */
@Serializable data class Device(val name: String, val id: String, val platform: String, val kind: String, val ready: Boolean, val note: String? = null)

/** The device cannot be used. */
class DeviceException(message: String) : Exception(message)

class Devices(private val tools: Tools) {
    /** Emulators that Runner turned on, by their virtual device. A stopped run leaves one that is still booting. */
    private val started = java.util.concurrent.ConcurrentHashMap<String, dev.runner.process.RunningProcess>()

    fun variables() = tools.variables()

    suspend fun list(): List<Device> = coroutineScope {
        val android = async { android() }; val simulators = async { simulators() }; val phones = async { iphones() }
        val all = android.await() + phones.await() + simulators.await()
        // Two simulators may have one name. The place in the list tells them apart then.
        all.groupBy { it.name }.flatMap { (_, same) -> if (same.size == 1) same else same.map { it.copy(name = "${it.name} (${it.id.take(8)})") } }
            .sortedWith(compareByDescending<Device> { it.ready }.thenBy { it.kind != "phone" }.thenBy { it.name })
    }

    private suspend fun android(): List<Device> {
        val lines = tools.ask("adb", "devices", "-l")?.takeIf { it.ok }?.lines ?: return emptyList()
        val running = lines.mapNotNull { line -> Regex("""^(\S+)\s+(device|offline|unauthorized)\b(.*)$""").find(line)?.destructured }.map { (serial, state, rest) ->
            val emulator = serial.startsWith("emulator-")
            val name = (if (emulator && state == "device") tools.ask("adb", "-s", serial, "emu", "avd", "name")?.lines?.firstOrNull()?.trim()?.ifEmpty { null } else null)
                ?: Regex("""model:(\S+)""").find(rest)?.groupValues?.get(1) ?: serial
            Device(name.replace('_', ' '), serial, "android", if (emulator) "emulator" else "phone", state == "device", when (state) {
                "unauthorized" -> "Allow USB debugging on the phone's screen."; "offline" -> "The phone does not answer. Connect it again."; else -> null
            })
        }
        val off = tools.ask("emulator", "-list-avds")?.takeIf { it.ok }?.lines.orEmpty().map { it.trim() }.filter { Regex("""[\w.-]+""").matches(it) }.map { Device(it.replace('_', ' '), it, "android", "emulator", false) }
        return running + off.filter { device -> running.none { it.kind == "emulator" && it.name == device.name } }
    }

    private suspend fun simulators(): List<Device> {
        val text = tools.ask("xcrun", "simctl", "list", "devices", "available", "-j", limit = 1.minutes)?.takeIf { it.ok }?.text ?: return emptyList()
        val runtimes = runCatching { Json.parseToJsonElement(text).jsonObject["devices"] as? JsonObject }.getOrNull() ?: return emptyList()
        return runtimes.flatMap { (runtime, devices) ->
            val system = Regex("""iOS-([\d-]+)$""").find(runtime)?.groupValues?.get(1)?.replace('-', '.') ?: return@flatMap emptyList()
            (devices as? JsonArray).orEmpty().map { it.jsonObject }.map { Device("${it.text("name")}, iOS $system", it.text("udid"), "ios", "simulator", it.text("state") == "Booted") }
        }
    }

    private suspend fun iphones(): List<Device> {
        if (tools.find("xcrun") == null) return emptyList()
        val file = Files.createTempFile("runner-devices", ".json")
        return try {
            tools.ask("xcrun", "devicectl", "list", "devices", "--json-output", file.toString())
            val devices = Json.parseToJsonElement(file.readText()).jsonObject.child("result")?.get("devices") as? JsonArray
            devices.orEmpty().map { it.jsonObject }.filter { it.child("hardwareProperties")?.text("platform") == "iOS" }.map {
                val connected = it.child("connectionProperties")?.get("transportType") != null
                val system = it.child("deviceProperties")?.text("osVersionNumber").orEmpty()
                Device("${it.child("deviceProperties")?.text("name")}, iOS $system".removeSuffix(", iOS "), it.child("hardwareProperties")!!.text("udid"), "ios", "phone", connected, if (connected) null else "Connect the iPhone with a cable and unlock it.")
            }
        } catch (_: Exception) { emptyList() } finally { file.deleteIfExists() }
    }

    /** The device to test on, turned on if it can be. Without [wanted] the first one that is ready. */
    suspend fun prepare(wanted: String?, log: (String) -> Unit): Device {
        val all = list()
        val device = if (wanted == null) all.firstOrNull { it.ready } ?: throw DeviceException("No phone, emulator or simulator is running. Choose a device for the run, or connect one.")
        else all.firstOrNull { it.name == wanted || it.id == wanted } ?: throw DeviceException("The device \"$wanted\" was not found on this computer.")
        if (device.ready) return device
        if (device.kind == "phone") throw DeviceException("${device.name} is not ready. ${device.note.orEmpty()}".trim())
        log("Starting ${device.name}")
        if (device.kind == "simulator") {
            tools.ask("xcrun", "simctl", "boot", device.id, limit = 1.minutes)
            tools.ask("xcrun", "simctl", "bootstatus", device.id, limit = 4.minutes)?.takeIf { it.ok } ?: throw DeviceException("${device.name} did not start.")
            return device.copy(ready = true)
        }
        val emulator = started[device.id]?.takeIf { it.isAlive } ?: tools.start(tools.find("emulator") ?: throw DeviceException("The Android emulator was not found."), listOf("-avd", device.id, "-no-snapshot-save")).also { started[device.id] = it }
        val start = TimeSource.Monotonic.markNow()
        while (start.elapsedNow() < 4.minutes) {
            if (!emulator.isAlive) throw DeviceException("${device.name} did not start. Try it in Android Studio.")
            val running = android().firstOrNull { it.kind == "emulator" && it.name == device.name.replace(Regex(" \\([^)]*\\)$"), "") && it.ready }
            if (running != null && tools.ask("adb", "-s", running.id, "shell", "getprop", "sys.boot_completed")?.text?.trim() == "1") return running
            delay(2.seconds)
        }
        emulator.stop()
        throw DeviceException("${device.name} did not start in 4 minutes.")
    }
}

private fun JsonObject.child(name: String) = get(name) as? JsonObject
private fun JsonObject.text(name: String) = (get(name) as? JsonPrimitive)?.contentOrNull.orEmpty()
