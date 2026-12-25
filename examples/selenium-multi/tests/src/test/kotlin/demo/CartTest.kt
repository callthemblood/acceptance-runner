package demo

import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.extension.ExtendWith
import org.openqa.selenium.By
import kotlin.test.Test
import kotlin.test.assertEquals

@ExtendWith(ScreenshotOnFailure::class)
class CartTest {
    private val driver get() = Browser.driver

    @BeforeEach fun open() { Browser.open(System.getenv("SHOP_URL") ?: "http://localhost:8180") }

    @Test fun cart_is_empty_at_first() = assertEquals("0", text("count"))

    @Test fun adds_an_item() {
        driver.findElement(By.id("add")).click()
        assertEquals("1", text("count"))
    }

    @Test fun counts_the_total() {
        repeat(2) { driver.findElement(By.id("add")).click() }
        assertEquals("8", text("total"))
    }

    private fun text(id: String) = driver.findElement(By.id(id)).text
}
