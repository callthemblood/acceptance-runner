package demo

import org.junit.jupiter.api.extension.RegisterExtension
import org.openqa.selenium.By
import kotlin.test.Test
import kotlin.test.assertTrue

class SettingsTest {
    @RegisterExtension @JvmField val phone = Phone()

    /** The rows of the first screen, as each system names them. */
    private fun row(ios: String, android: String): By =
        if (phone.isIos) By.xpath("//*[@label='$ios']") else By.xpath("//*[contains(@text, '$android')]")

    @Test fun settings_open() = assertTrue(phone.driver.findElement(row("General", "Network")).isDisplayed)

    @Test fun a_page_opens() {
        phone.driver.findElement(row("General", "Network")).click()
        assertTrue(phone.driver.findElement(row("About", "Internet")).isDisplayed)
    }
}
