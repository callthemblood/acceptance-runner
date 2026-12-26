#!/bin/sh
# Makes local git repositories out of the examples, so that Runner has something to run:
#   examples/prepare.sh ~/runner-examples
# Every repository has a branch "main" that passes and a branch "broken" with one failure.
# The Selenium tests also have a branch "slow" to try Stop on.
set -eu
[ $# -eq 1 ] || { echo "usage: $0 FOLDER" >&2; exit 2; }
from=$(cd "$(dirname "$0")" && pwd)
[ ! -e "$1" ] || { echo "$1 already exists." >&2; exit 1; }
mkdir -p "$1/repos" "$1/selenium-multi" "$1/playwright-mono" "$1/appium-phone"
to=$(cd "$1" && pwd)

commit() { git -C "$1" add -A; git -C "$1" -c user.name=Demo -c user.email=demo@example.com -c commit.gpgsign=false commit -q -m "$2"; }
repository() { # source name
  mkdir "$to/repos/$2"
  (cd "$from/$1" && tar -cf - --exclude=node_modules --exclude=dist --exclude=build --exclude=.gradle --exclude=.kotlin --exclude=test-results --exclude=runner.yaml .) | tar -xf - -C "$to/repos/$2"
  printf 'node_modules/\ndist/\nbuild/\n.gradle/\n.kotlin/\ntest-results/\n' > "$to/repos/$2/.gitignore"
  git init -q -b main "$to/repos/$2"
  commit "$to/repos/$2" "Add the example"
}
change() { sed "$2" "$1" > "$1.new"; mv "$1.new" "$1"; }

repository selenium-multi/app app
git -C "$to/repos/app" switch -q -c broken
change "$to/repos/app/cart.js" 's/count \* PRICE/count + PRICE/'
commit "$to/repos/app" "Break the total"
git -C "$to/repos/app" switch -q main

repository selenium-multi/tests tests
git -C "$to/repos/tests" switch -q -c slow
change "$to/repos/tests/src/test/kotlin/demo/CartTest.kt" 's/fun cart_is_empty_at_first() =/fun cart_is_empty_at_first() = Thread.sleep(120_000).let {/; s/assertEquals("0", text("count"))/assertEquals("0", text("count")) }/'
commit "$to/repos/tests" "Wait for two minutes"
git -C "$to/repos/tests" switch -q main

repository playwright-mono tracker
git -C "$to/repos/tracker" switch -q -c broken
change "$to/repos/tracker/vite.config.js" 's/ANSWER = 204/ANSWER = 500/'
commit "$to/repos/tracker" "Break the server"
git -C "$to/repos/tracker" switch -q main

repository appium-phone phone-tests

for example in selenium-multi playwright-mono appium-phone; do
  sed -e '/^# {repos}/d' -e "s|{repos}|$to/repos|g" "$from/$example/runner.yaml" > "$to/$example/runner.yaml"
done
echo "Add one of these as a project in Runner:"
for example in playwright-mono selenium-multi appium-phone; do echo "  $to/$example/runner.yaml"; done
