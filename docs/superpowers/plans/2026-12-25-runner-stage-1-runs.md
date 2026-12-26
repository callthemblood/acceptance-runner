# Runner, етап 1: рани. План реалізації

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** локальний застосунок, який бере гілки одного чи кількох репозиторіїв, збирає й піднімає проєкт, запускає Selenium або Playwright тести та показує поточний ран, історію й конфігурацію.

**Architecture:** сервер на Kotlin читає `runner.yaml`, тримає чергу на один ран і виконує етапи через зовнішні команди (git, docker, gradle, npx). Стан лежить у SQLite, логи й артефакти у файлах. React-інтерфейс працює через HTTP API та отримує події рану через SSE; зібраний інтерфейс віддає сам сервер.

**Tech Stack:** Kotlin 2.3.0, Gradle 9.2.1, Ktor, kotlinx.serialization, kaml, sqlite-jdbc, JUnit 5; React 19, TypeScript, Vite, TanStack Query, npm-пакет `yaml`, Vitest, Playwright.

**Spec:** `docs/superpowers/specs/2026-12-25-runner-design.md`

## Що не входить

- Сторінки Pages і Release (етапи 2 і 3). Їхніх вкладок в інтерфейсі ще немає.
- Копії гілок `qa/...`: це крок релізу. Ізоляцію вже дають зафіксовані коміти.
- Вибір тестів за сторінкою: потребує матриці з етапу 2.
- `flutter test`: має власний формат звіту.
- Windows.

## Global Constraints

- Інтерфейс повністю англійський, лише темна тема. Кольори: тло `#1a1d21`, картка `#23282d`, лінія `#343a42`, текст `#d6dae0`, приглушений `#a3aab5`, акцент `#5fb3b8`.
- Код запускається на JDK 21 і новіших.
- Версії, не названі в Tech Stack: найновіші стабільні на момент завдання 1. Записати в `gradle/libs.versions.toml` і `web/package-lock.json`, далі не міняти.
- Сервер слухає лише `127.0.0.1:7070` (`RUNNER_PORT`).
- Дані лежать у `~/.runner` (`RUNNER_HOME`): `runner.db`, `mirrors/`, `work/<runId>/`, `runs/<runId>/`.
- Робочі копії користувача не змінюються. Runner ніколи не робить force push; на етапі 1 не робить push узагалі.
- Значення секретів не потрапляють у базу й логи: замість них `***`.
- Одночасно виконується один ран.
- Логи й артефакти зберігаються 30 днів, результати тестів назавжди.
- Репозиторій публічний: у коді, прикладах і тестах немає назв, адрес чи даних реальних компаній.
- SQL лише такий, що працює і в SQLite, і в PostgreSQL.

## Review Focus

1. **Проєкт користувача вже запущений у Docker.** `docker compose down -v` не має зачепити його контейнери та бази. Тест: завдання 6.
2. **На адресі готовності вже хтось відповідає.** Ран зупиняється до запуску, а не тестує чужий застосунок. Тест: завдання 6.
3. **`runner.yaml` змінили руками, поки відкритий редактор.** Збереження не затирає ці зміни, а коментарі у файлі лишаються. Тести: завдання 9 і 12.
4. **Git просить пароль або ключ недоступний.** Ран падає зі зрозумілою причиною, а не висить. Тест: завдання 3.
5. **Команда тестів упала до першого тесту або звіт порожній.** Ран не зелений. Тест: завдання 7.

## Рішення під час виконання

Завдання 10–12 зроблені першими; сервер (завдання 1–9) має відповідати контракту `web/src/api/types.ts` і `web/src/api/client.ts`.

- **Живі лічильники.** Додано подію SSE `progress {passed, failed, skipped, total|null}`. Selenium: XML-файли в міру появи. Playwright: рядки репортера `list`.
- **Лог.** `GET /runs/{id}/log` повертає `{from, lines}` (останні 2000 рядків), подія `log` має номер рядка `n`: `{source, n, line}`. Так після перепідключення рядки не дублюються.
- **Новий ран.** `POST /runs` має `confirmed`; `environment` може бути `null`, коли застосунок запускають тести.
- **Історія.** `GET /runs` повертає новіші рани першими, з `counts {passed, new, known, flaky, skipped}`.
- **Коди помилок** у полі `error`: `commands_not_approved` (409, `commands`, `hash`), `confirmation_required` (409), `config_changed` (409, `text`, `hash`), `invalid_config` (422, `errors`), `git` (502), `not_found` (404). Завжди є `message`.
- **Maven.** Для `-Dtest=` метод стоїть після `#` (`A#x`), бо Surefire читає `A.x` як назву класу.
- **Compose.** Для всіх команд рану перед `docker` стоїть перевірка `docker-guard.sh`. Вона не пропускає чужу назву проєкту Compose і томи зі сталою назвою, навіть якщо Compose запускає скрипт. Наприкінці Runner сам прибирає контейнери, томи й образи рану.
- **Playwright.** Тести отримують `CI=1`, інакше `webServer` міг би взяти застосунок, який уже відкритий на цьому порту.
- **Flaky.** Позначка можлива лише тоді, коли застосунок піднято з вибраних комітів. Для адреси, куди деплоїть хтось інший, падіння лишається New.
- **Кеш збірки.** Звіт, старший за запуск тестів, дає ERROR: тести насправді не виконувались.
- **Змінні команд.** Крім `RUNNER_DIR_<ПАПКА>`, команди отримують `RUNNER_URL` (адреса середовища) і `RUNNER_RUN_ID`.
- **Нестабільні тести.** У списку лише тести, результат яких змінився щонайменше двічі: одна зміна означає, що тест зламали або полагодили.
- **Код `invalid_request`** (400): запит не можна виконати, причина в `message`.
- **Шлях до проєкту.** Якщо `runner.yaml` ще немає, `POST /projects` створює його.

## Структура

```
server/src/main/kotlin/dev/runner/
  config/    ProjectConfig.kt, ConfigParser.kt        читання й перевірка runner.yaml
  scan/      FolderScanner.kt                         розпізнавання папок
  git/       GitClient.kt                             дзеркала, гілки, розгортання коміту
  process/   ProcessRunner.kt, SecretMask.kt          зовнішні команди, зупинка дерева процесів
  env/       EnvironmentManager.kt                    підйом, готовність, зупинка
  tests/     TestFramework.kt, JUnitReport.kt         команда фреймворку, розбір результатів
  run/       Run.kt, RunExecutor.kt, RunQueue.kt, FailureClassifier.kt
  store/     Database.kt, RunStore.kt, ProjectStore.kt, Retention.kt
  api/       Server.kt, Routes.kt, LocalOnly.kt
  Main.kt
server/src/main/resources/db/001_init.sql
web/src/     api/, components/, pages/{NewRun,CurrentRun,History,Configuration,Folders}/
examples/    selenium-multi/{app,tests}, playwright-mono/
```

---

### Task 1: Каркас і конфігурація

**Files:**
- Create: `settings.gradle.kts`, `gradle/libs.versions.toml`, `gradlew`, `server/build.gradle.kts`, `.gitignore`, `README.md`
- Create: `server/src/main/kotlin/dev/runner/config/{ProjectConfig,ConfigParser}.kt`
- Test: `server/src/test/kotlin/dev/runner/config/ConfigParserTest.kt`

**Interfaces — Produces:**

```kotlin
enum class FolderUse { APP, TESTS }                       // yaml: app, tests
enum class StartMode { ENVIRONMENT, BY_TESTS }            // yaml: environment (типово), by-tests

data class RepoConfig(val url: String, val branch: String)
data class FolderConfig(
    val repo: String, val path: String = "/", val use: FolderUse,
    val build: String? = null, val start: StartMode = StartMode.ENVIRONMENT, val pages: String? = null,
    val framework: String? = null,                        // selenium | playwright, для tests обов'язково
    val install: String? = null, val run: String? = null, val results: String? = null,
    val artifacts: String? = null, val pageObjects: String? = null,
    val envFile: String? = null, val secrets: List<String> = emptyList(),
)
data class EnvironmentConfig(
    val folder: String? = null, val start: String? = null, val stop: String? = null,
    val ready: String? = null, val timeout: Duration = 10.minutes,
    val url: String? = null, val confirm: Boolean = false,
    val envFile: String? = null, val secrets: List<String> = emptyList(),
)
data class KnownFailure(val test: String, val cause: String)
data class ProjectConfig(
    val project: String, val repos: Map<String, RepoConfig>, val folders: Map<String, FolderConfig>,
    val environments: Map<String, EnvironmentConfig> = emptyMap(),
    val knownFailures: List<KnownFailure> = emptyList(),
)
data class ConfigError(val line: Int?, val field: String, val message: String)
sealed interface ParseResult { data class Ok(val config: ProjectConfig); data class Invalid(val errors: List<ConfigError>) }
object ConfigParser { fun parse(text: String): ParseResult }
```

YAML-ключі в `snake_case` (`page_objects`, `env_file`, `known_failures`). Розділ `release` парсер приймає й ігнорує до етапу 3.

- [x] **Step 1: Написати тести, що падають.** Обидва приклади YAML зі специфікації (з доданим `framework`) дають `Ok`. Окремі тести на `Invalid`:

```kotlin
@Test fun `unknown repo names the folder and line`() {
    val errors = invalid(yaml(folderRepo = "missing"))
    assertEquals(ConfigError(6, "folders.e2e.repo", "Repository \"missing\" is not defined in repos."), errors.single())
}
@Test fun `path cannot leave the repository`() =
    assertEquals("Path must stay inside the repository.", invalid(yaml(path = "../other")).single().message)
@Test fun `url cannot start with a dash`() =
    assertEquals("Repository address is not valid.", invalid(yaml(url = "--upload-pack=x")).single().message)
@Test fun `tests folder needs a run command`() =
    assertEquals("folders.e2e.run", invalid(yaml(run = null)).single().field)
@Test fun `release section is accepted`() = assertIs<ParseResult.Ok>(parse(specExample))
```

- [x] **Step 2:** `./gradlew :server:test --tests '*ConfigParserTest'`. Очікувано: FAIL, немає `ConfigParser`.
- [x] **Step 3:** Реалізувати типи й `ConfigParser.parse`. Рядок помилки брати з розташування вузла kaml. Невідоме поле є помилкою, крім усього в `release`.
- [x] **Step 4:** Та сама команда. Очікувано: PASS.
- [x] **Step 5:** `git commit -m "Read and validate runner.yaml"`

### Task 2: Розпізнавання папок

**Files:** Create `scan/FolderScanner.kt`; Test `scan/FolderScannerTest.kt`

**Interfaces — Produces:**

```kotlin
enum class SuggestedUse { APP, TESTS, PAGES, PART, SKIP, ENVIRONMENT }
data class FolderSuggestion(val path: String, val kind: String, val reason: String, val use: SuggestedUse, val config: FolderConfig?)
class FolderScanner { fun scan(root: Path, repo: String): List<FolderSuggestion> }   // відсортовано за path, корінь "/" перший
```

- [x] **Step 1: Написати тести, що падають** на тимчасових папках:

| Дерево | Очікування |
|---|---|
| `pubspec.yaml` із `flutter:`, `android/build.gradle.kts`, `ios/Runner.xcodeproj/`, `test/acceptance/playwright.config.ts` | `/` APP Flutter; `android`, `ios` PART; `test/acceptance` TESTS Playwright з `install=npm ci`, `run=npx playwright test` |
| `playwright.config.ts` містить `webServer` | застосунок у тому ж репозиторії отримує `start = BY_TESTS` |
| `build.gradle.kts` із `org.seleniumhq.selenium` | TESTS Selenium, `run=./gradlew test --tests {filter}`, `results=build/test-results/**/*.xml` |
| `build.gradle.kts` без Selenium | APP, `kind = "Gradle"` |
| `angular.json`; `package.json` із `react` | APP Angular; APP React |
| `lib/features/` з ≥ 3 підпапками | PAGES |
| `docker-compose.yml` | ENVIRONMENT |
| `node_modules/x/playwright.config.ts`, папка з `.gitignore` | немає в результаті |
| символічне посилання на батьківську папку | сканування завершується, посилання пропущене |

- [x] **Step 2:** `./gradlew :server:test --tests '*FolderScannerTest'`. Очікувано: FAIL.
- [x] **Step 3:** Реалізувати. Список файлів: `git ls-files` (у розгорнутому коміті він уже враховує `.gitignore`), якщо це не git, обхід без посилань і `node_modules`.
- [x] **Step 4:** Очікувано: PASS. **Step 5:** `git commit -m "Suggest how to use repository folders"`

### Task 3: Зовнішні команди та git

**Files:** Create `process/{ProcessRunner,SecretMask}.kt`, `git/GitClient.kt`; Test `process/ProcessRunnerTest.kt`, `git/GitClientTest.kt`

**Interfaces — Produces:**

```kotlin
class SecretMask(values: Collection<String>) { fun apply(line: String): String }   // значення від 4 символів, найдовші перші
data class CommandSpec(val command: String, val dir: Path, val env: Map<String, String> = emptyMap())
interface RunningProcess { suspend fun await(): Int; fun stop() }                    // stop: усе дерево процесів, через 10 с примусово
class ProcessRunner { fun start(spec: CommandSpec, mask: SecretMask, onLine: (String) -> Unit): RunningProcess }   // через /bin/sh -c

data class Branch(val name: String, val sha: String)
class GitException(message: String) : Exception(message)
class GitClient(home: Path, processes: ProcessRunner) {
    suspend fun fetch(url: String)
    suspend fun branches(url: String): List<Branch>
    suspend fun resolve(url: String, branch: String): String      // повний SHA
    suspend fun checkout(url: String, sha: String, target: Path)  // відокремлений HEAD
}
```

- [x] **Step 1: Написати тести, що падають:** рядки приходять по черзі; код виходу повертається; `stop()` зупиняє дочірній `sleep 60`; секрет `s3cret-value` у виводі стає `***`. Git-тести працюють із локальним bare-репозиторієм: гілки; SHA; розгортання старого коміту після нових; `GitException("Branch \"x\" was not found.")`.

```kotlin
@Test fun `git never waits for a password`() = runTest(timeout = 20.seconds) {
    val e = assertFailsWith<GitException> { git.fetch(serverAnswering401.url) }
    assertContains(e.message!!, "no access")
}
```

- [x] **Step 2:** Запустити обидва класи. Очікувано: FAIL.
- [x] **Step 3:** Реалізувати. Git: `clone --mirror`, далі `fetch --prune`; назва дзеркала це SHA-256 адреси. Середовище `GIT_TERMINAL_PROMPT=0`, `GIT_SSH_COMMAND=ssh -o BatchMode=yes`, аргументи передавати масивом, перед адресою `--`. Повідомлення без доступу: `Git has no access to <url>. Check the key or sign-in on this computer.`
- [x] **Step 4:** Очікувано: PASS. **Step 5:** `git commit -m "Run external commands and check out commits"`

### Task 4: Команда фреймворку й розбір результатів

**Files:** Create `tests/{TestFramework,JUnitReport}.kt`; Test `tests/{TestFrameworkTest,JUnitReportTest}.kt`; фікстури `server/src/test/resources/junit/{selenium,playwright,broken}.xml`

**Interfaces — Produces:**

```kotlin
sealed interface Selection { data object All; data class Names(val names: List<String>) }
data class TestCommand(val command: String, val env: Map<String, String>, val resultsGlob: String)
interface TestFramework { fun command(folder: FolderConfig, selection: Selection, reportDir: Path): TestCommand }
fun frameworkOf(id: String): TestFramework                       // "selenium", "playwright"

enum class TestStatus { PASSED, FAILED, SKIPPED }
data class TestResult(val name: String, val status: TestStatus, val seconds: Double, val cause: String?, val details: String?, val attachments: List<String>)
object JUnitReport { fun read(files: List<Path>): List<TestResult> }   // name: "Class.method" або "file › title"
```

- [x] **Step 1: Написати тести, що падають:**

```kotlin
// selenium, run = "./gradlew test --tests {filter}"
All                      -> "./gradlew test"
Names(["A.x", "B.y"])    -> "./gradlew test --tests 'A.x' --tests 'B.y'"
Names(["A.it's"])        -> "./gradlew test --tests 'A.it'\\''s'"
// run = "mvn test -Dtest={filter}"
Names(["A.x", "B.y"])    -> "mvn test -Dtest='A.x,B.y'"
// playwright, run = "npx playwright test"
All                      -> "npx playwright test --reporter=list,junit"   // env PLAYWRIGHT_JUNIT_OUTPUT_FILE=<reportDir>/junit.xml
Names(["a.spec.ts › Cart › adds (1)"]) -> "... --grep 'Cart adds \\(1\\)'"
// run = "npm test"
All                      -> "npm test -- --reporter=list,junit"
```

`JUnitReport`: `failure` і `error` дають FAILED; `cause` це перший рядок повідомлення; `[[ATTACHMENT|path]]` із `system-out` потрапляє в `attachments`; пошкоджений файл дає `ReportException` з назвою файлу; зовнішня XML-сутність не читається.

- [x] **Step 2:** Очікувано: FAIL. **Step 3:** Реалізувати. Правило `{filter}`: якщо він окремий аргумент, повторюється разом із попередньою опцією; якщо частина аргументу, назви з'єднуються комою; для `All` прибирається разом з опцією.
- [x] **Step 4:** Очікувано: PASS. **Step 5:** `git commit -m "Build test commands and read JUnit results"`

### Task 5: Сховище та класифікація падінь

**Files:** Create `run/{Run,FailureClassifier}.kt`, `store/{Database,RunStore,ProjectStore,Retention}.kt`, `resources/db/001_init.sql`; Test `store/RunStoreTest.kt`, `run/FailureClassifierTest.kt`, `store/RetentionTest.kt`

**Interfaces — Produces:**

```kotlin
enum class Stage { BRANCHES, BUILD, STARTUP, TESTS, REPORT }
enum class RunStatus { QUEUED, RUNNING, PASSED, FAILED, ERROR, STOPPED, INTERRUPTED }
enum class FailureLabel { NEW, KNOWN, FLAKY }
data class FolderRef(val folder: String, val branch: String, val sha: String?)
data class RunRequest(val projectId: Long, val refs: Map<String, String>, val testsFolder: String, val environment: String, val selection: Selection)
data class StageState(val stage: Stage, val status: String, val seconds: Double?)
data class LabeledResult(val result: TestResult, val label: FailureLabel?)
data class Run(val id: Long, val request: RunRequest, val refs: List<FolderRef>, val status: RunStatus, val reason: String?,
               val stages: List<StageState>, val createdAt: Instant, val finishedAt: Instant?)
class FailureClassifier(private val store: RunStore) { fun label(run: Run, known: List<KnownFailure>, results: List<TestResult>): List<LabeledResult> }
class RunStore { fun create(r: RunRequest): Run; fun update(run: Run); fun get(id: Long): Run?; fun list(filter: RunFilter): List<Run>
                 fun saveResults(id: Long, r: List<LabeledResult>); fun results(id: Long): List<LabeledResult>
                 fun compare(a: Long, b: Long): List<ResultChange>; fun flaky(projectId: Long, lastRuns: Int = 10): List<FlakyTest> }
class ProjectStore { fun add(configPath: Path): Project; fun list(): List<Project>; fun approvedCommands(id: Long): String?; fun approve(id: Long, hash: String) }
```

`refs` у `RunRequest`: ключ це папка з `folders`, значення гілка. Так тести можуть іти з іншої гілки того ж репозиторію.

- [x] **Step 1: Написати тести, що падають:** ран і результати читаються після повторного відкриття бази; порівняння двох ранів показує лише змінені тести; `flaky` рахує зміни результату. Класифікація: KNOWN, коли збігається тест і початок причини; та сама назва з іншою причиною дає NEW; FLAKY, коли тест проходив на тому ж наборі SHA; на інших SHA дає NEW. Retention: файли рану, старшого за 30 днів, видалені, результати на місці, активний ран не зачеплений.
- [x] **Step 2:** Очікувано: FAIL. **Step 3:** Реалізувати на JDBC. **Step 4:** Очікувано: PASS.
- [x] **Step 5:** `git commit -m "Store runs and label failures"`

### Task 6: Середовище

**Files:** Create `env/EnvironmentManager.kt`; Test `env/EnvironmentManagerTest.kt`

**Interfaces — Produces:**

```kotlin
class EnvironmentException(message: String) : Exception(message)
interface StartedEnvironment { suspend fun stop() }
class EnvironmentManager(processes: ProcessRunner, http: ReadinessProbe) {
    suspend fun start(runId: Long, env: EnvironmentConfig, dir: Path, mask: SecretMask, onLine: (String) -> Unit): StartedEnvironment
    suspend fun cleanUp(runId: Long, env: EnvironmentConfig, dir: Path)   // після аварійного завершення Runner
}
```

- [x] **Step 1: Написати тести, що падають** із підставною командою замість Docker, яка пише своє середовище у файл:

```kotlin
@Test fun `compose uses a project name of its own`() = assertEquals("runner-42", envSeenByStart["COMPOSE_PROJECT_NAME"])
@Test fun `stop uses the same project name`()       = assertEquals("runner-42", envSeenByStop["COMPOSE_PROJECT_NAME"])
@Test fun `address already in use stops the run`()  = assertEquals(
    "Something already answers at $url. Stop it and run again.", failureOf { start(ready = url) })
```

Також: готовність за кодом 2xx; тайм-аут дає `The application did not respond within 1s.`; якщо команда впала, `stop` усе одно виконується; `url` без `start` нічого не запускає.

- [x] **Step 2:** Очікувано: FAIL. **Step 3:** Реалізувати. **Step 4:** Очікувано: PASS.
- [x] **Step 5:** `git commit -m "Start and stop the application safely"`

### Task 7: Виконання рану

**Files:** Create `run/RunExecutor.kt`; Test `run/RunExecutorTest.kt`

**Interfaces — Consumes:** завдання 1, 3, 4, 5, 6. **Produces:**

```kotlin
sealed interface RunEvent { data class StageChanged(val state: StageState); data class Log(val source: String, val line: String)   // tests | application
                            data class Finished(val status: RunStatus, val reason: String?) }
class RunExecutor { suspend fun execute(run: Run, config: ProjectConfig, emit: (RunEvent) -> Unit): Run }   // скасування корутини = Stop
```

- [x] **Step 1: Написати тести, що падають** на локальних git-репозиторіях і командах `sh`:

| Ситуація | Статус і причина |
|---|---|
| Усе пройшло | PASSED |
| Є NEW | FAILED |
| Лише KNOWN або FLAKY | PASSED |
| Жодного виконаного тесту | FAILED, `No tests were executed.` |
| Код виходу ≠ 0, падінь немає | ERROR, `The test command ended with code 3, but no test failed.` |
| Збірка впала | ERROR, етап BUILD, тести не запускались |
| Папки немає на гілці | ERROR, `Folder test/acceptance does not exist on branch dev.` |
| Скасування під час тестів | STOPPED, середовище зупинене |

Окремі тести: дві папки одного репозиторію на одній гілці мають один SHA й одну копію; тести з іншої гілки дають другу копію; за `start: by-tests` середовище не піднімається; репозиторії лежать поруч як `work/<runId>/<ключ repo>`, а кожна команда отримує `RUNNER_DIR_<ПАПКА>` (наприклад, `RUNNER_DIR_WEB`), щоб Compose одного репозиторію знаходив інший; `env_file` (шлях на комп'ютері) передається змінними й копіюється в папку як `.env`, якщо його там немає, бо у свіжому коміті цього файлу не буває.

- [x] **Step 2:** Очікувано: FAIL.
- [x] **Step 3:** Реалізувати. Порядок: fetch і SHA всіх репозиторіїв, розгортання, `build`, середовище, `install`, тести, збір звіту й вкладень у `runs/<id>/`, класифікація, прибирання `work/<id>` у `NonCancellable`. Лог пишеться у файл і в події.
- [x] **Step 4:** Очікувано: PASS. **Step 5:** `git commit -m "Execute a run from branches to report"`

### Task 8: Черга

**Files:** Create `run/RunQueue.kt`; Test `run/RunQueueTest.kt`

**Interfaces — Produces:**

```kotlin
class CommandsNotApproved(val commands: List<String>, val hash: String) : Exception()
class RunQueue { fun submit(r: RunRequest): Run; fun stop(id: Long); fun events(id: Long): Flow<RunEvent>; fun start(scope: CoroutineScope) }
```

- [x] **Step 1: Написати тести, що падають:** два рани ніколи не йдуть одночасно, порядок збережений; зупинка рану в черзі прибирає його без запуску; після перезапуску QUEUED виконується, RUNNING стає INTERRUPTED і для нього викликано `cleanUp`; зміна будь-якої команди в `runner.yaml` дає `CommandsNotApproved`, після `approve` ран приймається; середовище з `confirm: true` без підтвердження відхиляється.
- [x] **Step 2:** FAIL. **Step 3:** Реалізувати: одна корутина-виконавець. **Step 4:** PASS. **Step 5:** `git commit -m "Queue runs one at a time"`

### Task 9: HTTP API

**Files:** Create `api/{Server,Routes,LocalOnly}.kt`, `Main.kt`; Test `api/{RoutesTest,LocalOnlyTest}.kt`

**Interfaces — Produces** (JSON, префікс `/api`):

| Метод | Шлях | Призначення |
|---|---|---|
| GET, POST | `/projects` | список; додати за шляхом до `runner.yaml` або створити новий |
| GET, PUT | `/projects/{id}/config` | `{text, hash, errors}`; PUT `{text, baseHash}` |
| POST | `/projects/{id}/commands/approve` | `{hash}` |
| GET | `/projects/{id}/repos/{repo}/branches` | гілки |
| POST | `/projects/{id}/repos/{repo}/scan` | `{branch}` → пропозиції папок |
| GET, POST | `/runs` | історія з фільтрами `project, tests, branch, days`; новий ран |
| GET | `/runs/{id}`, `/runs/{id}/results`, `/runs/{id}/log?source=` | дані рану |
| GET | `/runs/{id}/events` | SSE: `stage`, `log`, `finished` |
| POST | `/runs/{id}/stop` | зупинити |
| GET | `/runs/{id}/files/{path}` | скриншот або trace |
| GET | `/runs/compare?a=&b=`, `/projects/{id}/flaky` | порівняння, нестабільні тести |

- [x] **Step 1: Написати тести, що падають:** успішний шлях кожного запиту; PUT зі старим `baseHash` дає 409, файл не змінений; PUT із помилкою дає 422 і номер рядка, файл не змінений; `files/../runner.db` дає 404; запит із чужим `Host` або `Origin` дає 403; POST без `Content-Type: application/json` дає 415; команди без схвалення дають 409 зі списком команд.
- [x] **Step 2:** FAIL. **Step 3:** Реалізувати. `Main` відкриває `http://127.0.0.1:7070` у браузері, якщо немає `--no-open`. **Step 4:** PASS. **Step 5:** `git commit -m "Serve the local API"`

### Task 10: Оболонка інтерфейсу й New run

**Files:** Create `web/` (Vite), `web/src/api/{client,types}.ts`, `web/src/components/*`, `web/src/pages/NewRun/*`; Test `web/src/pages/NewRun/NewRun.test.tsx`

**Interfaces — Produces:** `api` з функціями на кожен шлях завдання 9; компоненти `Tabs, Button, Select, Card, Table, Chip, StageBar`. Вигляд за макетами 1 і 1a.

- [x] **Step 1: Написати тести, що падають:** проєкт із кількома репозиторіями показує гілку для кожного; проєкт з одним репозиторієм показує одну гілку й список папок; `Take tests from another branch` надсилає іншу гілку лише для папки тестів; 409 із командами показує їх і кнопку `Approve and run`; вибір `Only failures of run N` надсилає назви впалих тестів; без проєктів видно `Add a project`.
- [x] **Step 2:** `npm --prefix web test`. FAIL. **Step 3:** Реалізувати; Gradle збирає `web` і кладе в ресурси сервера. **Step 4:** PASS. **Step 5:** `git commit -m "Add the New run page"`

### Task 11: Current run і History

**Files:** Create `web/src/pages/{CurrentRun,History}/*`; Test поруч

- [x] **Step 1: Написати тести, що падають:** події SSE змінюють етапи й лічильники; після розриву з'єднання дані перечитуються; `Stop` питає підтвердження; лог має перемикач Tests / Application і показує останні 2000 рядків; падіння відкриває причину, скриншот і посилання на trace; у History фільтри потрапляють в адресу сторінки, `None new` і `N new` відповідають даним, порівняння та нестабільні тести показані; порожня історія пояснює, як запустити перший ран.
- [x] **Step 2:** FAIL. **Step 3:** Реалізувати за макетами 2 і 4. **Step 4:** PASS. **Step 5:** `git commit -m "Add Current run and History pages"`

### Task 12: Configuration і Folders

**Files:** Create `web/src/pages/{Configuration,Folders}/*`, `web/src/config/editYaml.ts`; Test поруч

**Interfaces — Produces:** `setIn(text: string, path: (string | number)[], value: unknown): string`, `removeIn(text, path)`

- [x] **Step 1: Написати тести, що падають:**

```ts
it('keeps comments and the release section', () => {
  const next = setIn('# mine\nrepos:\n  a: { url: u, branch: dev } # main one\nrelease:\n  steps: []\n', ['repos', 'a', 'branch'], 'main');
  expect(next).toContain('# mine'); expect(next).toContain('# main one'); expect(next).toContain('steps: []');
});
```

Також: 409 під час збереження показує `The file changed on disk` з вибором `Reload` або `Keep editing`; 422 підсвічує поле; сканування показує пропозиції й нічого не зберігає до `Save`; повторне сканування не міняє вже налаштованих папок; папку можна додати руками; вибір PAGES записує `pages` застосунку, PART і SKIP нічого не записують.

- [x] **Step 2:** FAIL. **Step 3:** Реалізувати за макетами 6 і 6a на `parseDocument` з пакета `yaml`. **Step 4:** PASS. **Step 5:** `git commit -m "Edit configuration and folders"`

### Task 13: Приклади й наскрізна перевірка

**Files:** Create `examples/selenium-multi/{app,tests}`, `examples/playwright-mono/`, `e2e/stage1.spec.ts`, `.github/workflows/ci.yml`; Modify `README.md`

- [x] **Step 1: Написати сценарії, що падають.** Перед ними скрипт створює локальні git-репозиторії з `examples/`. Сценарії Playwright проти запущеного Runner:
  1. два репозиторії, Selenium, Docker Compose: ран зелений, результати видно в History;
  2. один репозиторій, Playwright із `webServer`: папки розпізнані, збережені, ран зелений;
  3. гілка `broken` у кожному прикладі: одне нове падіння зі скриншотом;
  4. `Stop` під час тестів: статус STOPPED, `docker ps` без контейнерів `runner-*`.
- [x] **Step 2:** `npx playwright test --config e2e`. FAIL. **Step 3:** Додати приклади й виправити знайдене. **Step 4:** PASS, також `./gradlew build`.
- [x] **Step 5:** README: що це, вимоги (JDK 21, git; Docker і Node за потреби), запуск `./gradlew run`, приклад `runner.yaml`.
- [x] **Step 6:** `git commit -m "Prove both example projects end to end"`

Етап готовий, коли обидва приклади працюють лише через `runner.yaml`, без змін у коді Runner.
