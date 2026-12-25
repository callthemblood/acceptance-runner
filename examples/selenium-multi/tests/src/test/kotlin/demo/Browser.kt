package demo

import org.junit.jupiter.api.extension.AfterEachCallback
import org.junit.jupiter.api.extension.ExtensionContext
import org.openqa.selenium.OutputType
import org.openqa.selenium.TakesScreenshot
import org.openqa.selenium.WebDriver
import org.openqa.selenium.chrome.ChromeDriver
import org.openqa.selenium.chrome.ChromeOptions
import java.io.File

object Browser {
    /** The watched driver, for tests. */
    lateinit var driver: WebDriver
        private set
    lateinit var chrome: ChromeDriver
        private set
    lateinit var evidence: RunnerEvidence
        private set

    fun open(url: String) {
        chrome = ChromeDriver(RunnerEvidence.record(ChromeOptions().addArguments("--headless=new", "--no-sandbox", "--window-size=1000,700")))
        evidence = RunnerEvidence()
        driver = evidence.watch(chrome)
        driver.get(url)
    }
}

/** Saves `build/screenshots/<Class>.<method>.png`, so that Runner can show it next to the test. */
class ScreenshotOnFailure : AfterEachCallback {
    override fun afterEach(context: ExtensionContext) {
        try {
            if (context.executionException.isPresent) {
                val file = File("build/screenshots/${context.requiredTestClass.simpleName}.${context.requiredTestMethod.name}.png")
                file.parentFile.mkdirs()
                (Browser.chrome as TakesScreenshot).getScreenshotAs(OutputType.FILE).copyTo(file, overwrite = true)
            }
            Browser.evidence.save(context, Browser.chrome)
        } finally {
            Browser.chrome.quit()
        }
    }
}
