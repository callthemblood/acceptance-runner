package dev.runner.mobile

import dev.runner.api.playwrightProjects
import dev.runner.process.ProcessRunner
import dev.runner.run.commitPage
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals

class DevicesTest {
    @TempDir lateinit var temp: Path
    private fun program(path: String, script: String) = temp.resolve(path).apply { parent.createDirectories(); writeText("#!/bin/sh\n$script\n"); toFile().setExecutable(true) }

    @Test fun `phones, emulators and simulators`() = runBlocking {
        val sdk = temp.resolve("Library/Android/sdk")
        program("Library/Android/sdk/platform-tools/adb", """case "$*" in *"avd name") echo Pixel_8; echo OK;; *) printf 'List of devices attached\nemulator-5554 device model:sdk_x\nR58 unauthorized usb:1\n';; esac""")
        program("Library/Android/sdk/emulator/emulator", "echo 'INFO | something'; echo Pixel_8; echo Tablet_API_36")
        program("bin/xcrun", """[ "${'$'}1" = simctl ] && echo '{"devices":{"com.apple.CoreSimulator.SimRuntime.iOS-27-3":[{"name":"iPhone 18","udid":"U1","state":"Shutdown"}],"com.apple.CoreSimulator.SimRuntime.watchOS-13-0":[{"name":"Watch","udid":"U2","state":"Booted"}]}}'""")
        val tools = Tools(ProcessRunner(), mapOf("PATH" to "${temp.resolve("bin")}:/usr/bin:/bin"), temp)
        assertEquals(sdk, tools.androidHome)
        assertEquals(
            listOf("Pixel 8 emulator-5554 true", "R58 R58 false", "Tablet API 36 Tablet_API_36 false", "iPhone 18, iOS 27.3 U1 false"),
            Devices(tools).list().map { "${it.name} ${it.id} ${it.ready}" },
        )
    }

    @Test fun `projects of a playwright configuration`() = assertEquals(
        listOf("Desktop Chrome", "Pixel 7"),
        playwrightProjects("export default defineConfig({ projects: [ { name: 'Desktop Chrome', use: {...devices['Desktop Chrome']} }, // { name: 'old' },\n { name: \"Pixel 7\", use: {} }, ...more ] })"),
    )

    @Test fun `pages of commits`() {
        assertEquals("https://github.com/team/app/commit/", commitPage("git@github.com:team/app.git"))
        assertEquals("https://gitlab.example.com/a/b/c/-/commit/", commitPage("https://me:pw@gitlab.example.com/a/b/c.git"))
        assertEquals("https://bitbucket.org/team/app/commits/", commitPage("ssh://git@bitbucket.org:7999/team/app.git"))
        assertEquals(null, commitPage("/home/me/app"))
    }
}
