package demo

import io.appium.java_client.AppiumDriver
import io.appium.java_client.android.AndroidDriver
import io.appium.java_client.android.options.UiAutomator2Options
import io.appium.java_client.ios.IOSDriver
import io.appium.java_client.ios.options.XCUITestOptions
import org.junit.jupiter.api.extension.AfterEachCallback
import org.junit.jupiter.api.extension.BeforeEachCallback
import org.junit.jupiter.api.extension.ExtensionContext
import org.openqa.selenium.OutputType
import org.openqa.selenium.WebDriver
import java.io.File
import java.net.URI
import java.time.Duration

/** Opens the settings of the phone that Runner chose. For your own app use `setApp` with a path below `RUNNER_DIR_…`. */
class Phone : BeforeEachCallback, AfterEachCallback {
    val isIos = System.getenv("RUNNER_PLATFORM") == "ios"
    private lateinit var original: AppiumDriver
    private lateinit var evidence: RunnerEvidence
    lateinit var driver: WebDriver
        private set

    override fun beforeEach(context: ExtensionContext) {
        val server = URI(System.getenv("APPIUM_URL")).toURL()
        val device = System.getenv("RUNNER_TARGET")
        original = if (isIos) IOSDriver(server, XCUITestOptions().setUdid(device).setBundleId("com.apple.Preferences").setWdaLaunchTimeout(Duration.ofMinutes(8)))
        else AndroidDriver(server, UiAutomator2Options().setUdid(device).setAppPackage("com.android.settings").setAppActivity(".Settings"))
        original.manage().timeouts().implicitlyWait(Duration.ofSeconds(10))
        evidence = RunnerEvidence()
        driver = evidence.watch(original)
    }

    override fun afterEach(context: ExtensionContext) {
        try {
            if (context.executionException.isPresent) {
                val file = File("build/screenshots/${context.requiredTestClass.simpleName}.${context.requiredTestMethod.name}.png")
                file.parentFile.mkdirs()
                original.getScreenshotAs(OutputType.FILE).copyTo(file, overwrite = true)
            }
            evidence.save(context, original)
        } finally { original.quit() }
    }
}
