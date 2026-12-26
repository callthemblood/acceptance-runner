# Runner

Runner checks a project before its release: it takes the branches you choose, starts the application from them, runs the Selenium or Playwright tests and shows what broke. It runs on your computer and keeps a history of every run.

- **Several repositories or one.** The application and the tests can live in separate repositories or in folders of one.
- **Exact commits.** Every run works on fresh copies. Your own working copies are never touched, and Runner never pushes anything.
- **Failures with a meaning.** A failure is New, Known (you marked it) or Flaky (you marked it, or the test also passed on the same commits).
- **Reports for QA.** Pass rate, average, median, fastest and slowest test, page loads, failed requests, and what changed since the run before.
- **Bug reports.** Steps, expected and actual result, the request that failed, browser and screenshot, ready to paste into Jira. You write the title and the description.
- **Answers after a failure.** Failures with one cause together, the commits since the last run that passed, and a check of stability that runs one test up to 50 times.
- **Phones.** Appium on phones, emulators and simulators, or the mobile projects of Playwright.
- **Coverage.** Which pages and elements the tests touch, and which none does.

Runner works on macOS and Linux.

## Start

You need JDK 21 or newer, git and Node.js 22 or newer (it builds the interface). Docker is needed only if your project starts with it.

```sh
./gradlew run
```

The page opens at http://127.0.0.1:7070. Add `--args=--no-open` to leave the browser alone. Runner accepts requests only from this computer.

| Variable | Meaning | Default |
| --- | --- | --- |
| `RUNNER_PORT` | Port of the page | `7070` |
| `RUNNER_HOME` | Folder for the database, repository mirrors, logs and screenshots | `~/.runner` |

Logs and screenshots are deleted after 30 days. Test results stay.

## Runner as a Mac application

```sh
scripts/update-app.sh
```

This takes new changes of the current branch from GitHub, builds `Runner.app` and puts it on the Desktop. Run it again after every change: it replaces the application and opens it. The old version stays until the new one has started once. `--local` builds the files as they are, without GitHub.

The application also looks for new changes itself and offers to update. It has a window of its own, brings its own Java and uses the settings of your terminal, such as `PATH`. Closing the window leaves runs going, and a notification tells when one ends. Quit ends them and stops their containers.

It needs macOS 14 or newer, and Xcode or Apple's command line tools to build. The signature is a local one, so the application is meant for the computer that built it. To give it to others, build with `RUNNER_SIGN_IDENTITY` set to your Apple Developer ID.

## Try it on the examples

```sh
examples/prepare.sh ~/runner-examples
```

This makes local repositories and prints the path of three `runner.yaml` files. Add one of them as a project. The first two have a branch `broken` with one failing test.

- `appium-phone`: opens the settings of a phone, emulator or simulator with Appium. It has no branch `broken`.
- `selenium-multi`: the application and its Selenium tests in two repositories, started with Docker Compose.
- `playwright-mono`: the application and its Playwright tests in one repository. The tests start the application.

These two use Google Chrome.

## Set up your project

Choose **New project…** in the list of projects and give the address of a repository. Runner looks through it, suggests which folder holds the tests and how the application starts, and writes `runner.yaml` for you. Then **Check setup** looks at git, programs, devices and settings, and says what to do about each thing that is missing. The **Guide** in Runner explains the rest in a few pages.

## runner.yaml

A project is one `runner.yaml`. Edit it by hand or on the Configuration page, which keeps your comments. Runner can also look through a repository and suggest how to use its folders.

```yaml
project: Demo shop
repos:
  app: { url: git@github.com:demo/shop.git, branch: main }
  tests: { url: git@github.com:demo/shop-tests.git, branch: main }
folders:
  app: { repo: app, path: /, use: app }
  tests:
    repo: tests
    path: /
    use: tests
    framework: selenium            # or playwright, or appium
    run: ./gradlew test --tests {filter}
    results: build/test-results/**/*.xml
    artifacts: build/screenshots
    env_file: ~/shop-tests.env     # settings on this computer
    secrets: [SHOP_PASSWORD]       # hidden in logs
    env: { API_URL: "${RUNNER_URL}/api", TZ: Europe/Warsaw }
    before: ./seed.sh              # after the application is ready
    after: ./clean.sh              # always, also after a failure
    timeout: 30m                   # end the tests after this time
    max_failures: 5                # what New run suggests
environments:
  local:
    folder: app
    start: docker compose up -d --build
    stop: docker compose down -v
    ready: [http://localhost:8080, tcp://localhost:5432]
    timeout: 10m
    services:                      # start before this, stop after it
      mail: { folder: app, start: npx maildev, ready: http://localhost:1080 }
  staging:
    url: https://staging.example.com
    confirm: true                  # ask before every run
known_failures:                    # these do not fail a run
  - { test: demo.CartTest.adds_an_item, cause: "Timeout", note: DEMO-12 }
flaky_tests:                       # neither do these
  - { test: demo.CartTest.counts_the_total, note: DEMO-14 }
presets:                           # saved runs
  - { name: Nightly, tests: tests, environment: local, branches: { app: main }, schedule: "02:00", days: [mon, tue, wed, thu, fri] }
coverage:                          # all of it is optional
  tests: list                      # ask Playwright for its tests, or "code" to read them
  tag: "@{page}"                   # the tag of a page's tests
  exclude: [old_page]           # pages that need no tests
  elements: false                  # do not look for data-testid
  rules: doc/**/*.md               # documents that define rules such as CRT-1
  rule_id: "[A-Z]{2,6}-\\d+"
coverage_links:                    # for tests whose page cannot be read from the code
  - { test: demo.ApiTest.is_up, page: /status }
```

**Folders**

- `use` is `app` or `tests`. `build` runs before the application starts, `install` before the tests.
- `start: by-tests` on an application means that the tests start it, as Playwright's `webServer` does.
- `{filter}` is where Runner puts the names when you repeat only the failures. For a full run it is left out together with its option. Playwright does not need it.
- `results` is where the JUnit XML files appear. Playwright does not need it either.
- `artifacts` is a folder or pattern with screenshots. A file belongs to the test whose method name is in its path.

**Commands.** `build`, `install`, `before`, `after`, `start` and `stop` take one command or a list. A list ends at the first command that fails:

```yaml
install:
  - npm ci
  - npx playwright install chromium
  - npm run build:app
```

**Variables.** `env` can stand at the top of the file for all commands, on a folder, on an environment and on a service. Later ones in this order win. `${NAME}` takes the value of another variable, for example `PATH: "${HOME}/flutter/bin:${PATH}"` or `JAVA_HOME: /opt/jdk-21`. An `env_file` wins over `env`, because it belongs to this computer. Variables of the environment also reach the tests. Passwords belong in `env_file`.

**When an application is ready.** All addresses in `ready` must answer with success. `ready_status: 401` waits for another status, and `tcp://host:port` only for an open port. `ready_text: Listening on` waits for a text in the output of `start`. Without any of these, Runner waits until `start` ends, as `docker compose up -d` does.

**Services** are commands that keep running beside the application: a second server, a mock, a mail box. They start one after another, each with its own `start`, `stop`, `folder`, `ready`, `timeout` and `env`.

**Marks.** The Tests page lists every test with its last runs. Mark one as flaky or as a known failure there or in a report, or choose several and run only those. With `cause`, a known failure counts only while its error starts with that text. Another error is New.

**Runs that did not finish** are never green. When fewer tests ran than expected, the report says how many. Runner compares with the last run of the same test code, or with what Playwright says. After a change of the test code a drop is only mentioned, because tests may have been removed.

**Stopping early.** In New run choose to stop after 1, 5 or 10 failures, when a red run is not worth waiting for. `max_failures` on the tests folder sets another suggestion, and on a saved run its own limit. Playwright stops by itself. For Selenium and Appium, Runner ends the tests when that many failures are in the report files, which appear class by class. Such a run is never green and is not compared with complete ones.

**Stopped runs keep their failures.** For Playwright, Runner adds a small reporter of its own that writes the reason of each failure into the log and the report as soon as a test ends. Playwright itself tells the reasons only at the very end.

**Saved runs** start with one click from New run, or by themselves at `schedule`, in the time of this computer. Runner has to be open. A start missed by up to 12 hours is made up for. Environments with `confirm: true` cannot be scheduled.

**What commands get**

- They run in their folder, with your own environment variables, `env` and `env_file`. The file is also copied to the folder as `.env` when there is none.
- `RUNNER_DIR_APP`, `RUNNER_DIR_TESTS` and so on hold the path of each folder. Repositories lie next to each other, so `../app` works too.
- `RUNNER_URL` is the `url` of the environment.

- `CI=1` is set for Playwright tests, so that `webServer` with `reuseExistingServer: !process.env.CI` never tests an application that you already have open. Set `CI` in `env_file` to change that.

**Docker Compose.** Each run gets a project name of its own, so your containers and databases are left alone. At the end its containers, volumes and images are removed. A command is stopped when it sets another project name, or when a volume in the Compose file has a fixed `name`. Volumes marked `external` are allowed: the run then uses your data.

**Build caches.** If Gradle takes test results from its build cache, the run ends with an error, because nothing was tested. Add `--rerun` after the test task: `./gradlew test --rerun --tests {filter}`.

**If you close Runner during a run,** it ends the tests and stops the application first. The run is marked as Interrupted, and waiting runs start next time. After a crash, containers are removed on the next start.

**Commands need your approval.** `runner.yaml` starts commands on your computer. When any of them changes, Runner shows them and asks before the next run.

**Access to git.** Runner uses the keys and sign-in that git already has on this computer. It never asks for a password.

## Browsers and devices

New run asks what to test on when there is a choice. The tests get the answer in `RUNNER_TARGET`.

- **Playwright:** Runner reads the names of the projects in `playwright.config` and passes the chosen one as `--project`.
- **Selenium:** list the names yourself, for example `targets: [Desktop, Pixel 7]` on the tests folder, and choose the browser in your code.
- **Appium:** set `framework: appium`. Runner shows the phones, emulators and simulators of this computer, turns on the one you choose, starts an Appium server for the run and stops it afterwards. The tests get `APPIUM_URL`, `RUNNER_TARGET` (the id of the device), `RUNNER_DEVICE` (its name) and `RUNNER_PLATFORM` (`android` or `ios`). An emulator that Runner turned on stays on until Runner is closed. If Appium is missing, Check setup installs it into Runner's own folder. Set `APPIUM_URL` in `env_file` to use a server of your own.

## Sharing

**Share** in a report copies a short summary for a chat, or saves the report as one HTML file with its screenshots. The file opens without Runner.

## Page loads, requests and steps

Reports and bug reports show what the browser did, when the tests record it.

- **Playwright:** Runner reads the traces. By default only failed tests have one. Set `trace: on` for the tests folder to measure every test. This makes runs somewhat slower. A report opens a trace in Playwright's viewer. Runner downloads the viewer from npm the first time.
- **Selenium:** copy [RunnerEvidence.kt](examples/selenium-multi/tests/src/test/kotlin/demo/RunnerEvidence.kt) into your tests. It is one file, and it does nothing outside Runner. Tests in other languages can write the same JSON into the folder `RUNNER_EVIDENCE_DIR`, one file per test.
- **Nothing recorded:** the steps of a bug report are read from the code of the test, and the report says so.

Values typed into fields that are named like a password, token or card are hidden, and so are tokens and sign-ins in addresses. Runner goes by the name of the field, so an unusual name can slip through. Look through a bug report before you send it all the same: a screenshot shows whatever was on the page.

## Coverage

The application is not started. Runner reads its code, and asks Playwright which tests there are.

- **Where tests come from.** For Playwright, Runner installs the packages of the lock file without their scripts and calls `npx playwright test --list --reporter=json`, which needs neither the application nor a browser. It loads the test code, so the commands of the project must be approved. When that does not work, the page says why, and the code is read instead. Selenium and Appium tests are always read from the code. Set `coverage.tests` to `code` to do that for Playwright too.
- **Own names for `test`.** Wrappers such as `export const scenario = test.extend(…)` and `export const feature = test.describe` are recognized, also when one wraps another.
- **Tags** tie a test to its pages: `@check_out` belongs to the page `check_out`. `{page}` in `coverage.tag` is the folder name of a page or the last fixed part of its address, `home` for `/`. Capitals do not matter, and `-` is the same as `_`. A test can have several tags and gets those of its groups. A test with the tag of a page is counted only there. In JUnit use `@Tag("check_out")`, in TestNG `groups`. A page without tests shows the tag that was looked for.
- **Rules.** With `coverage.rules`, a second table lists the rules of the documents. A rule is defined where a table row, a heading or a list item begins with its id, or where a list item ends with it in brackets. A test covers the rule whose id is in its title. Ids in titles that no document defines are listed too.

- **Pages** are the routes of Angular and React Router. For other applications set `pages` on the application folder, for example `lib/features/*`: every match is a page.
- **Elements** are the values of `data-testid` on a page. Set `test_id` when you use another attribute.
- **Tests without such a tag** reach pages through Page Objects, addresses and elements. `page_objects` on the tests folder says where Page Objects are, if not all over it.

This is reading, not measuring. Without tags it can miss a link that is built while a test runs. Such tests are listed, and you choose their page yourself. Routes whose path is computed are listed too.

## Development

```sh
./gradlew build                                  # server and interface with their tests
npm --prefix web run dev                         # interface with live reload, next to ./gradlew run
```

End-to-end tests need Docker and Google Chrome:

```sh
./gradlew :server:installDist
npm --prefix e2e ci
npm --prefix e2e test
```

The design and the plan are in [docs/superpowers](docs/superpowers).
