# Runner

Runner checks a project before its release: it takes the branches you choose, starts the application from them, runs the Selenium or Playwright tests and shows what broke. It runs on your computer and keeps a history of every run.

- **Several repositories or one.** The application and the tests can live in separate repositories or in folders of one.
- **Exact commits.** Every run works on fresh copies. Your own working copies are never touched, and Runner never pushes anything.
- **Failures with a meaning.** A failure is New, Known (you listed it) or Flaky (the test passed before on the same commits).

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

The application also looks for new changes itself and offers to update. It has a window of its own, brings its own Java and uses the settings of your terminal, such as `PATH`. Closing the window leaves runs going. Quit ends them and stops their containers.

It needs macOS 14 or newer, and Xcode or Apple's command line tools to build. The signature is a local one, so the application is meant for the computer that built it. To give it to others, build with `RUNNER_SIGN_IDENTITY` set to your Apple Developer ID.

## Try it on the examples

```sh
examples/prepare.sh ~/runner-examples
```

This makes local repositories and prints the path of two `runner.yaml` files. Add one of them as a project. Both have a branch `broken` with one failing test.

- `selenium-multi`: the application and its Selenium tests in two repositories, started with Docker Compose.
- `playwright-mono`: the application and its Playwright tests in one repository. The tests start the application.

Both use Google Chrome.

## Your project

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
    framework: selenium            # or playwright
    run: ./gradlew test --tests {filter}
    results: build/test-results/**/*.xml
    artifacts: build/screenshots
    env_file: ~/shop-tests.env     # settings on this computer
    secrets: [SHOP_PASSWORD]       # hidden in logs
environments:
  local:
    folder: app
    start: docker compose up -d --build
    stop: docker compose down -v
    ready: http://localhost:8080
    timeout: 10m
  staging:
    url: https://staging.example.com
    confirm: true                  # ask before every run
known_failures:
  - { test: demo.CartTest.adds_an_item, cause: "Timeout" }
```

**Folders**

- `use` is `app` or `tests`. `build` runs before the application starts, `install` before the tests.
- `start: by-tests` on an application means that the tests start it, as Playwright's `webServer` does.
- `{filter}` is where Runner puts the names when you repeat only the failures. For a full run it is left out together with its option. Playwright does not need it.
- `results` is where the JUnit XML files appear. Playwright does not need it either.
- `artifacts` is a folder or pattern with screenshots. A file belongs to the test whose method name is in its path.

**What commands get**

- They run in their folder, with your own environment variables and those from `env_file`. The file is also copied to the folder as `.env` when there is none.
- `RUNNER_DIR_APP`, `RUNNER_DIR_TESTS` and so on hold the path of each folder. Repositories lie next to each other, so `../app` works too.
- `RUNNER_URL` is the `url` of the environment.

- `CI=1` is set for Playwright tests, so that `webServer` with `reuseExistingServer: !process.env.CI` never tests an application that you already have open. Set `CI` in `env_file` to change that.

**Docker Compose.** Each run gets a project name of its own, so your containers and databases are left alone. At the end its containers, volumes and images are removed. A command is stopped when it sets another project name, or when a volume in the Compose file has a fixed `name`. Volumes marked `external` are allowed: the run then uses your data.

**Build caches.** If Gradle takes test results from its build cache, the run ends with an error, because nothing was tested. Add `--rerun` after the test task: `./gradlew test --rerun --tests {filter}`.

**If you close Runner during a run,** it ends the tests and stops the application first. The run is marked as Interrupted, and waiting runs start next time. After a crash, containers are removed on the next start.

**Commands need your approval.** `runner.yaml` starts commands on your computer. When any of them changes, Runner shows them and asks before the next run.

**Access to git.** Runner uses the keys and sign-in that git already has on this computer. It never asks for a password.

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
