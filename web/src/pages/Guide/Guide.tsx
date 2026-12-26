import { Link } from 'react-router';

const PARTS = [['start', 'First run'], ['read', 'Read a report'], ['failure', 'After a failure'], ['marks', 'Flaky and known'], ['evidence', 'Better reports'], ['selenium-mobile', 'Mobile in Selenium'], ['playwright-mobile', 'Mobile in Playwright'], ['appium', 'Appium'], ['settings', 'More in runner.yaml'], ['plan', 'Saved runs'], ['coverage', 'Coverage'], ['trouble', 'When it does not work']] as const;

/** A short manual. It says what to do, and leaves the reasons to the README. */
export function Guide() {
  return (
    <div className="guide">
      <nav aria-label="Guide">{PARTS.map(([id, name]) => <a key={id} href={`#${id}`} onClick={(e) => { e.preventDefault(); document.getElementById(id)?.scrollIntoView(); }}>{name}</a>)}</nav>
      <div>
        <section><h1>Guide</h1><p>Runner takes the branches you choose, starts the application from them, runs the tests and shows what broke.</p></section>
        <section id="start"><h2>First run</h2>
          <ol>
            <li>Choose <Link to="/new-project">New project…</Link> in the list of projects. Give the address of the repository with the tests, and of the application if it is in another one.</li>
            <li>Look through what Runner found: which folder holds the tests, which command runs them, how the application starts.</li>
            <li>Press <b>Create and check</b>. Every red line says what to do. Yellow ones can wait.</li>
            <li>Press <b>Set up a run</b>, choose the branches and press <b>Start run</b>. Runner shows the commands once and asks for your approval.</li>
          </ol></section>
        <section id="read"><h2>Read a report</h2>
          <ul>
            <li><b>Overview</b>: what was run, the results, the failures, and the commits since the last run where everything passed.</li>
            <li><b>Performance</b>: times of the tests, page loads, requests, and the slowest of each.</li>
            <li><b>Log</b>: what the tests and the application wrote.</li>
            <li><b>Share</b> gives a summary for a chat, or the report as one file.</li>
          </ul></section>
        <section id="failure"><h2>After a failure</h2>
          <ul>
            <li>Failures with the same cause are counted together. Press a cause to see only its tests.</li>
            <li>Open a test for its error, screenshot and trace.</li>
            <li><b>Everything is red?</b> In New run choose “Stop after 5 failures”. The log says why a Playwright test failed right after it, and a stopped run keeps these reasons.</li>
            <li><b>Repeat failed</b> runs only the failures, on the same commits.</li>
            <li><b>Check stability</b> runs one test up to 50 times on the same commits, and says whether it is stable, flaky or broken.</li>
            <li><b>Bug report</b> writes steps, expected and actual result, the failed request, browser and commits. You add the title and the description. Rounds of one test, and tests that failed on the same request, are one bug. The files are copied or downloaded beside the text.</li>
          </ul></section>
        <section id="marks"><h2>Flaky and known failures</h2>
          <p>Mark a test in a report or on the <Link to="/tests">Tests</Link> page. A marked failure does not fail a run. A known failure can be tied to its error, so that another error of the same test is still new. When a marked test passes five times in a row, Runner suggests to remove the mark.</p></section>
        <section id="evidence"><h2>Better reports</h2>
          <p><b>Playwright</b>: set Traces to “For every test” in the folder settings.</p>
          <p><b>Selenium and Appium</b>: copy <span className="mono">RunnerEvidence.kt</span> from the example <span className="mono">examples/selenium-multi</span> into your tests, and wrap the driver:</p>
          <pre className="mono">{`val evidence = RunnerEvidence()
val driver = evidence.watch(ChromeDriver(RunnerEvidence.record(ChromeOptions())))
// after each test, before driver.quit()
evidence.save(context, driver)`}</pre></section>
        <section id="selenium-mobile"><h2>Mobile web in Selenium</h2>
          <p>Write the devices into the folder settings, for example <span className="mono">Desktop, Pixel 7</span>. New run then asks for one, and the tests get it in <span className="mono">RUNNER_TARGET</span>:</p>
          <pre className="mono">{`val options = ChromeOptions()
val target = System.getenv("RUNNER_TARGET") ?: "Desktop"
if (target != "Desktop") options.setExperimentalOption("mobileEmulation", mapOf("deviceName" to target))`}</pre></section>
        <section id="playwright-mobile"><h2>Mobile web in Playwright</h2>
          <p>Add a project for each device to <span className="mono">playwright.config.ts</span>. Runner finds them by itself, and New run asks which one to use.</p>
          <pre className="mono">{`projects: [
  { name: 'Desktop', use: { ...devices['Desktop Chrome'] } },
  { name: 'Pixel 7', use: { ...devices['Pixel 7'] } },
  { name: 'iPhone 15', use: { ...devices['iPhone 15'] } },
]`}</pre>
          <p className="quiet">These are browsers that behave like a phone. For real phones use Appium. The browser still names this computer as its platform, so an application that looks at <span className="mono">navigator.platform</span>, as Flutter does, shows its desktop side on a Mac and its phone side on Linux. Set it in the tests:</p>
          <pre className="mono">{`await context.addInitScript(() =>
  Object.defineProperty(navigator, 'platform', { get: () => 'Linux armv81' }));`}</pre></section>
        <section id="appium"><h2>Real phones, emulators and simulators with Appium</h2>
          <ol>
            <li>Choose the framework Appium for the folder with tests.</li>
            <li>Open <Link to="/configuration/check">Check setup</Link>. Runner can install Appium and its drivers into its own folder.</li>
            <li>In New run choose the device. An emulator or simulator that is off is started for you. A phone needs USB debugging, an iPhone also a signed WebDriverAgent.</li>
          </ol>
          <p>Runner starts Appium for each run. The tests get everything from the environment:</p>
          <pre className="mono">{`val options = UiAutomator2Options()
    .setUdid(System.getenv("RUNNER_TARGET"))
    .setApp(System.getenv("RUNNER_DIR_APP") + "/app/build/outputs/apk/debug/app-debug.apk")
val driver = AndroidDriver(URI(System.getenv("APPIUM_URL")).toURL(), options)`}</pre>
          <p className="quiet">RUNNER_DIR_APP is the folder with the key “app” in runner.yaml. RUNNER_PLATFORM is android or ios, RUNNER_DEVICE the name of the device.</p></section>
        <section id="settings"><h2>More in runner.yaml</h2>
          <p>All of this can stand in the file. The forms have most of it under “More settings”.</p>
          <pre className="mono">{`env: { TZ: Europe/Warsaw }        # for all commands
folders:
  e2e:
    install: [npm ci, npm run build:app]
    env: { API_URL: "\${RUNNER_URL}/api" }
    before: ./seed.sh             # after the application is ready
    after: ./clean.sh             # always
    timeout: 30m
environments:
  local:
    start: npm start
    ready: [http://localhost:3000, tcp://localhost:5432]
    ready_text: Listening on      # or a text in the output
    services:                     # start first, stop last
      api: { folder: api, start: ./gradlew bootRun, ready: http://localhost:8080/health }`}</pre></section>
        <section id="plan"><h2>Saved runs</h2><p>In New run press <b>Save this run…</b>. Give a time, and it starts by itself while Runner is open.</p></section>
        <section id="coverage"><h2>Coverage</h2>
          <p>Give tests the tag of their page. For the folder <span className="mono">lib/features/check_out</span> or the address <span className="mono">/check-out</span> it is <span className="mono">@check_out</span>:</p>
          <pre className="mono">{`test.describe('Check-out', { tag: '@check_out' }, () => { … });

// runner.yaml, only if the usual is not right
coverage:
  tag: "@{page}"
  exclude: [old_page]
  rules: doc/**/*.md     # a table of rules such as CRT-1`}</pre>
          <p>Press <b>Scan the code</b> on the <Link to="/coverage">Coverage</Link> page to see which pages no test opens. For a test without a page, choose the page yourself.</p></section>
        <section id="trouble"><h2>When it does not work</h2>
          <ul>
            <li><b>Git has no access</b>: <span className="mono">git ls-remote</span> with the same address must work in the terminal without a question.</li>
            <li><b>The application did not respond</b>: open Log, then Application. Check the address in “Readiness check”.</li>
            <li><b>The web server that the tests start did not answer</b>: the application probably has to be built first. Add the build to the install commands.</li>
            <li><b>No tests were executed</b>: check the test command and “Result files” of the folder.</li>
            <li><b>Results from a cache</b>: add <span className="mono">--rerun</span> after the Gradle test task.</li>
            <li><b>Settings and passwords</b>: put them into a file on this computer and give its path as <span className="mono">env_file</span>. They are hidden in logs.</li>
          </ul></section>
      </div>
    </div>
  );
}
