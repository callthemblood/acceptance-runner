package dev.runner.coverage

import dev.runner.config.CoverageLink
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createParentDirectories
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals

class CoverageTest {
    @TempDir lateinit var temp: Path
    private val app get() = temp.resolve("app").createDirectories()
    private val tests get() = temp.resolve("tests").createDirectories()
    private fun Path.file(path: String, text: String) = resolve(path).createParentDirectories().writeText(text.trimIndent())

    private fun angular() {
        app.file("angular.json", "{}")
        app.file("src/app/app.routes.ts", """
            import { Routes } from '@angular/router';
            // { path: 'old', component: OldComponent },
            export const routes: Routes = [
              { path: '', redirectTo: 'leads', pathMatch: 'full' },
              { path: 'login', loadComponent: () => import('./login/login.component').then(m => m.LoginComponent) },
              { path: '', component: ShellComponent, canActivate: [authGuard], children: [
                { path: 'leads', component: LeadsComponent, data: { title: 'Leads, all' } },
                { path: 'leads/:id', component: LeadDetailsPage },
              ] },
              { path: 'clients', loadChildren: () => import('./clients/clients.routes').then((m) => m.CLIENT_ROUTES) },
              { path: '**', component: NotFoundComponent },
            ];
        """)
        app.file("src/app/clients/clients.routes.ts", "export const CLIENT_ROUTES: Routes = [{ path: '', component: ClientsComponent }, { path: 'new', component: NewClientComponent }];")
        app.file("src/app/login/login.component.ts", "@Component({ selector: 'app-login', template: `<input data-testid=\"login-email\"><button data-testid='login-submit'>Go</button>` })\nexport class LoginComponent {}")
        app.file("src/app/leads/leads.component.ts", "@Component({\n  selector: 'app-leads',\n  templateUrl: './leads.component.html',\n})\nexport class LeadsComponent {}")
        app.file("src/app/leads/leads.component.html", "<app-menu></app-menu><!-- x --><button data-testid=\"lead-add\"></button><tr *ngFor=\"let l of leads\" [attr.data-testid]=\"'lead-row-' + l.id\"></tr><b [attr.data-testid]=\"id\"></b>")
        app.file("src/app/leads/lead-details.ts", "@Component({ templateUrl: 'lead-details.html' }) export class LeadDetailsPage {}")
        app.file("src/app/leads/lead-details.html", "<app-menu/><h1 data-testid=\"lead-name\"></h1>")
        app.file("src/app/menu.ts", "@Component({ selector: 'app-menu', template: '<a data-testid=\"menu-leads\"></a>' }) export class MenuComponent {}")
        app.file("src/app/clients/clients.component.ts", "@Component({ selector: 'app-clients', template: '<app-menu></app-menu><i data-testid=\"client-search\"></i>' }) export class ClientsComponent {}")
        app.file("src/app/clients/new.ts", "@Component({ template: '<i data-testid=\"client-save\"></i>' }) export class NewClientComponent {}")
    }

    @Test fun `angular routes, lazy ones and nested templates`() {
        angular()
        assertEquals(
            listOf(
                AppPage("/clients", "clients", setOf("client-search", "menu-leads")), AppPage("/clients/new", "new client", setOf("client-save")),
                AppPage("/leads", "leads", setOf("lead-add", "lead-row-*", "menu-leads")), AppPage("/leads/:id", "lead details", setOf("lead-name", "menu-leads")),
                AppPage("/login", "login", setOf("login-email", "login-submit")),
            ),
            AppPages(app).find(null),
        )
    }

    @Test fun `react routes as elements and as objects`() {
        app.file("package.json", """{ "dependencies": { "react": "1" } }""")
        app.file("src/App.tsx", """
            import { Cart } from './pages/Cart';
            import Orders from './pages/Orders';
            const Help = lazy(() => import('./pages/Help'));
            export const App = () => (
              <Routes>
                <Route path="/" element={<Layout />}>
                  <Route index element={<Cart limit={x > 2 ? 1 : 2} />} />
                  <Route path="orders" element={<Orders />} />
                  <Route path="help" element={<Help />} />
                  <Route path="*" element={<NotFound />} />
                </Route>
              </Routes>
            );
        """)
        app.file("src/pages/Cart.tsx", "import { Row } from '../Row';\nexport function Cart() { return <div><button data-testid=\"cart-pay\" /><Row /></div>; }\nexport function Other() { return <i data-testid=\"other\" />; }")
        app.file("src/Row.tsx", "export const Row = ({ id }) => <p data-testid={`row-\${id}`} />;")
        app.file("src/pages/Orders.tsx", "export default function Orders() { return <i data-testid={'orders'} />; }")
        app.file("src/pages/Help.tsx", "const Help = () => <i data-testid=\"help\" />;\nexport default Help;")
        assertEquals(listOf(AppPage("/", "cart", setOf("cart-pay", "row-*")), AppPage("/help", "help", setOf("help")), AppPage("/orders", "orders", setOf("orders"))), AppPages(app).find(null))

        app.file("src/App.tsx", "import { Cart } from './pages/Cart';\nconst router = createBrowserRouter([{ path: '/', children: [{ index: true, element: <Cart /> }, { path: 'c/:id', Component: Cart }] }]);")
        assertEquals(listOf("/", "/c/:id"), AppPages(app).find("react-routes").map { it.path })
    }

    @Test fun `react without a router is one page, folders can be pages`() {
        app.file("package.json", "{}")
        app.file("src/main.jsx", "function Tracker() { return <p data-id=\"left\" />; }\ncreateRoot(document.body).render(<StrictMode><Tracker /></StrictMode>);")
        assertEquals(listOf(AppPage("/", "tracker", setOf("left"))), AppPages(app, "data-id").find(null))
        app.file("lib/features/goal_list/view.dart", "Text('x', key: const Key('goal-title'))"); app.file("lib/features/home/home.dart", "")
        assertEquals(listOf(AppPage("goal_list", "goal list", setOf("goal-title")), AppPage("home", "home", emptySet())), AppPages(app).find("lib/features/*"))
    }

    private fun kotlinTests() {
        tests.file("src/main/kotlin/pages/LeadsPage.kt", """
            package pages
            class LeadsPage(private val driver: WebDriver) {
                private val addButton = By.cssSelector("[data-testid='lead-add']")
                private val menu = By.cssSelector("[data-testid=menu-leads]")
                fun open() = apply { driver.get(BASE + "/leads") }
                fun add(): LeadDetailsPage {
                    driver.findElement(addButton).click()
                    return LeadDetailsPage(driver)
                }
                fun row(id: Int) = driver.findElement(By.cssSelector("[data-testid='lead-row-${'$'}id']"))
            }
        """)
        tests.file("src/main/kotlin/pages/LeadDetailsPage.kt", "package pages\nclass LeadDetailsPage(val driver: WebDriver) { fun name() = driver.findElement(testId(\"lead-name\")).text }")
        tests.file("src/main/kotlin/pages/LoginForm.kt", "package pages\nclass LoginForm(val driver: WebDriver) { fun login() { type(\"login-email\", \"a\"); click(\"login-submit\") } }")
        tests.file("src/test/kotlin/crm/LeadTest.kt", """
            package crm
            class LeadTest : BaseTest() {
                private lateinit var leads: LeadsPage
                // @Test fun commented() {}
                @BeforeEach fun login() { LoginForm(driver).login() }
                @Test
                @DisplayName("x { y")
                fun `adds a lead (new)`() {
                    leads = LeadsPage(driver).open()
                    assertEquals("Ann", leads.add().name())
                }
                @Test fun rows() = assertTrue(open().row(5).isDisplayed)
                @Test fun health() { assertEquals(200, http.get("/health").status) }
                private fun open(): LeadsPage = LeadsPage(driver)
                    .open()
                @Nested inner class Clients {
                    @Test fun search() { driver.get("http://localhost:4200/clients?x=1"); click("client-search") }
                }
            }
        """)
    }

    @Test fun `kotlin tests with page objects`() {
        angular(); kotlinTests()
        val coverage = CoverageScanner.scan(listOf(CoverageScanner.App("web", app, null, "data-testid")), CoverageScanner.Tests(tests, "src/main/kotlin/pages"), "now", emptyMap())
        assertEquals(listOf("crm.LeadTest.adds a lead (new)", "crm.LeadTest.rows", "crm.LeadTest.health", "crm.LeadTest\$Clients.search"), coverage.tests)
        val pages = coverage.pages.associateBy { it.path }
        val add = "crm.LeadTest.adds a lead (new)"; val rows = "crm.LeadTest.rows"
        assertEquals(listOf(PageTest(add, "LeadsPage"), PageTest(rows, "LeadsPage")), pages.getValue("/leads").tests)
        assertEquals(mapOf("lead-add" to listOf(add), "lead-row-*" to listOf(rows), "menu-leads" to emptyList()), pages.getValue("/leads").elements.associate { it.id to it.tests })
        assertEquals(listOf(PageTest(add, "LeadDetailsPage")), pages.getValue("/leads/:id").tests)
        assertEquals(4, pages.getValue("/login").tests.size)
        assertEquals(listOf(PageTest("crm.LeadTest\$Clients.search", "address")), pages.getValue("/clients").tests)
        assertEquals(emptyList(), pages.getValue("/clients/new").tests)

        tests.file("src/test/kotlin/crm/LeadTest.kt", "package crm\nclass LeadTest { @Test fun health() { assertEquals(200, http.get(\"/health\").status) } }")
        val alone = CoverageScanner.scan(listOf(CoverageScanner.App("web", app, null, "data-testid")), CoverageScanner.Tests(tests, "src/main/kotlin/pages"), "now", emptyMap())
        assertEquals(listOf("crm.LeadTest.health"), alone.unlinked)
        val linked = alone.with(listOf(CoverageLink("crm.LeadTest.health", "/clients")))
        assertEquals(emptyList(), linked.unlinked)
        assertEquals(listOf(PageTest("crm.LeadTest.health", "manual")), linked.pages.single { it.path == "/clients" }.tests)
    }

    @Test fun `playwright tests, names as in the report`() {
        app.file("package.json", "{}")
        app.file("src/main.jsx", "createRoot(x).render(<BrowserRouter><Routes><Route path=\"/\" element={<Home/>} /><Route path=\"/goals\" element={<Goals/>} /></Routes></BrowserRouter>);\nfunction Home() { return <p data-testid=\"left\" />; }\nfunction Goals() { return <p data-testid=\"goal\" />; }")
        tests.file("playwright.config.ts", "export default { testDir: './specs' }")
        tests.file("specs/goals.spec.ts", """
            import { GoalsPage } from '../pages/goals';
            test.describe('Goals', () => {
              test.beforeEach(async ({ page }) => { await page.goto('/goals'); });
              test('shows (1)', async ({ page }) => { const goals = new GoalsPage(page); await goals.check(); });
            });
            test('left', async ({ page }) => { await expect(page.getByTestId('left')).toBeVisible(); });
            test('api', async ({ request }) => {});
        """)
        tests.file("pages/goals.ts", "export class GoalsPage {\n  readonly goal = this.page.getByTestId('goal');\n  constructor(private page: Page) {}\n  async check() { await expect(this.goal).toBeVisible(); }\n}")
        val coverage = CoverageScanner.scan(listOf(CoverageScanner.App("web", app, null, "data-testid")), CoverageScanner.Tests(tests, "pages"), "now", emptyMap())
        assertEquals(listOf("goals.spec.ts › Goals › shows (1)", "goals.spec.ts › left", "goals.spec.ts › api"), coverage.tests)
        assertEquals(listOf("goals.spec.ts › api"), coverage.unlinked)
        assertEquals(listOf("goals.spec.ts › Goals › shows (1)"), coverage.pages.single { it.path == "/goals" }.elements.single().tests)
        assertEquals(listOf(PageTest("goals.spec.ts › left", "element")), coverage.pages.single { it.path == "/" }.tests)
    }

    @Test fun `react pages behind wrappers and constants`() {
        app.file("package.json", "{}")
        app.file("tsconfig.json", "{ \"compilerOptions\": { \"paths\": { \"@pages/*\": [\"./src/pages/*\"] } } }")
        app.file("src/paths.ts", "export const ROUTES = { CART: '/cart', orders: { LIST: '/orders' } } as const;")
        app.file("src/pages/Cart.tsx", "export function CartPage() { return <p data-testid=\"total\" />; }")
        app.file("src/pages/Orders.tsx", "export function OrdersPage() { return <p data-testid=\"list\" />; }")
        app.file("src/main.tsx", """
            import { CartPage } from '@pages/Cart';
            import { OrdersPage } from '@pages/Orders';
            const x = <Routes>
              <Route path={ROUTES.CART} element={<RequireAuth><CartPage /></RequireAuth>} />
              <Route path={ROUTES.orders.LIST} element={<Suspense fallback={<Spinner />}><OrdersPage /></Suspense>} />
              <Route path={build('x')} element={<CartPage />} />
            </Routes>;
        """)
        val finder = AppPages(app)
        assertEquals(listOf("/cart" to setOf("total"), "/orders" to setOf("list")), finder.find(null).map { it.path to it.elements })
        assertEquals(listOf("build('x')"), finder.skipped)
    }

    @Test fun `angular routes through aliases and default exports`() {
        app.file("angular.json", "{}")
        app.file("tsconfig.json", "{ \"compilerOptions\": { \"baseUrl\": \"./\", \"paths\": { \"@app/*\": [\"src/app/*\"] } } }")
        app.file("src/app/app.routes.ts", "export default [{ path: 'cart', loadChildren: () => import('@app/cart/cart.routes') }, { path: 'help', component: HelpComponent }] satisfies Routes;")
        app.file("src/app/cart/cart.routes.ts", "export default [{ path: 'pay', loadComponent: () => import('@app/cart/pay').then(m => m.PayComponent) }] satisfies Routes;")
        app.file("src/app/cart/pay.ts", "@Component({ selector: 'pay', template: `<b data-testid=\"ok\"></b>` }) export class PayComponent {}")
        assertEquals(listOf("/cart/pay" to setOf("ok"), "/help" to emptySet()), AppPages(app).find(null).map { it.path to it.elements })
    }

    @Test fun `java annotations with braces`() {
        tests.file("ATest.java", """
            package demo;
            class ATest {
              @Test(groups = {"smoke"}) public void one() { go(); }
              @ParameterizedTest @CsvSource({"a, b", "c, d"}) void two(String a, String b) { go(); }
              @Test void three() { go(); }
            }
        """)
        assertEquals(listOf("demo.ATest.one", "demo.ATest.two", "demo.ATest.three"), TestSources.find(tests).map { it.name })
    }

    @Test @org.junit.jupiter.api.Timeout(20) fun `large suites are read quickly`() {
        app.file("package.json", "{}")
        app.file("src/main.jsx", "createRoot(x).render(<BrowserRouter><Routes>" + (1..100).joinToString("") { "<Route path=\"/p$it\" element={<P$it/>} />" } + "</Routes></BrowserRouter>);\n" +
            (1..100).joinToString("\n") { p -> "function P$p() { return <p>" + (1..12).joinToString("") { "<i data-testid=\"e$p-$it\" />" } + "</p>; }" })
        for (file in 1..100) tests.file("t$file.spec.ts", (1..20).joinToString("\n") { "test('t$it', async ({ page }) => { await page.goto('/p$file'); await page.getByTestId('e$file-${it % 12 + 1}').click(); await page.locator('[data-testid=\"e$file-1\"]').click(); });" })
        val coverage = CoverageScanner.scan(listOf(CoverageScanner.App("web", app, null, "data-testid")), CoverageScanner.Tests(tests, null), "now", emptyMap())
        assertEquals(2000, coverage.tests.size)
        assertEquals(20, coverage.pages.single { it.path == "/p7" }.elements.single { it.id == "e7-1" }.tests.size)
    }

    @Test fun `fields that the constructor fills`() {
        app.file("package.json", "{}")
        app.file("src/main.jsx", "createRoot(x).render(<BrowserRouter><Routes><Route path=\"/goals\" element={<Goals/>} /></Routes></BrowserRouter>);\nfunction Goals() { return <p><i data-testid=\"goal\" /><i data-testid=\"other\" /></p>; }")
        tests.file("playwright.config.ts", "export default {}")
        tests.file("goals.spec.ts", "test('shows', async ({ page }) => { const goals = new GoalsPage(page); await goals.check(); });")
        tests.file("pages/goals.ts", "export class GoalsPage {\n  readonly goal: Locator;\n  readonly other: Locator;\n\n  constructor(private page: Page) {\n    this.goal = page.getByTestId('goal');\n    this.other = page\n      .getByTestId('other');\n  }\n  async check() { await expect(this.goal).toBeVisible(); }\n  async rest() { await this.other.click(); }\n}")
        val coverage = CoverageScanner.scan(listOf(CoverageScanner.App("web", app, null, "data-testid")), CoverageScanner.Tests(tests, "pages"), "now", emptyMap())
        assertEquals(mapOf("goal" to listOf("goals.spec.ts › shows"), "other" to emptyList()), coverage.pages.single().elements.associate { it.id to it.tests })
    }

    @Test fun `steps are read from the code when nothing was recorded`() {
        tests.file("CartTest.kt", """
            package demo
            class CartTest {
                @BeforeEach fun open() { Browser.open("http://localhost:8180/cart") }
                @Test fun pays() {
                    val cart = CartPage(driver)
                    cart.addItem("Tea") // twice
                    driver.findElement(By.id("password")).sendKeys("hunter2")
                    driver.findElement(By.id("pay")).click()
                    assertEquals("8", cart.total())
                }
            }
        """)
        assertEquals(
            listOf("Open http://localhost:8180/cart", "Cart: add item \"Tea\"", "Enter ••• in \"password\"", "Click \"pay\"", "Check: assertEquals(\"8\", cart.total())"),
            TestSources.steps(TestSources.find(tests), "demo.CartTest.pays").map { it.text },
        )
        assertEquals(emptyList(), TestSources.steps(TestSources.find(tests), "demo.CartTest.other"))
    }
}
