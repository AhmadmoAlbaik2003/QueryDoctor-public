# Code quality roadmap

Written 26 December 2026. The class structure was settled before ([`cleanup-plan.md`](cleanup-plan.md)) and matches
the report ([`design-map.md`](design-map.md)). This plan asks what is still missing.

## 1. What was measured

| Question | Tool | Result |
|---|---|---|
| Is code repeated? | PMD CPD | No repeated block |
| Would the tests notice a mistake? | PIT | 640 of 656 small changes are caught (98%) |
| Does the compiler warn? | `javac -Xlint:all` | 5 calls of outdated parser methods; 5 notes on serialization, which is never used |
| Are there likely bugs in the Java code? | SpotBugs, strictest setting | No bug. 3 result records shared their lists with the caller |
| Are there likely bugs in the TypeScript code? | Biome | No bug. One function too complex, one name that hides a built-in function |
| Are the packages safe? | `npm audit` | 6 moderate warnings, all in development tools. The extension does not contain them |
| Who runs all this? | – | **Nobody, unless they remember to** |

So the code did not need another restructuring. The gap was the last row: nothing kept the quality from dropping.

## 2. Steps

| # | Step | What it prevents | Status |
|---|---|---|---|
| Q1 | Fix the compiler warnings; the tests and CI treat a new one as an error | Outdated calls that break with the next version of a library | Done |
| Q2 | SpotBugs in the build (`mvn verify -Pquality -DskipTests`); result records copy their lists | Null errors, wrong comparisons, shared data that changes later | Done |
| Q3 | Biome in `npm run check`, with the rule against forgotten `await`; `skip` in `text/sql.ts` split into one function per kind of text | Errors of an asynchronous call that nobody sees | Done |
| Q4 | Fixed versions of `glob` and `minimatch` for the development tools | Known weaknesses | Done |
| Q5 | CI on GitHub (`.github/workflows/ci.yml`): all of the above and the Java integration tests, on Java 21 and Linux | A push that breaks something unnoticed | Done |
| Q6 | `.editorconfig` | Mixed indentation and line endings from different editors | Done |
| Q7 | CI builds the Windows package with the newest Temurin 25, runs the unit tests with that Java, and installs and starts it in VS Code | A package that only one computer can build | Done |
| Q8 | `extension/scripts/build.mjs` refuses a Java that is not from Temurin | Passing on an Oracle JDK, whose license sets more conditions | Done |
| Q9 | OSV-Scanner in CI for the Java libraries, also every Monday | Known weaknesses in the engine; `npm audit` sees only the extension | Done. In `eval` it sees only the libraries named there, not guava 33.1.0, which the TPC-H generator brings along and which has a known weakness (GHSA-xxph-c9ww-hj94). The package does not contain it |

## 3. Decisions

- **A warning is an error only in `scripts/test-all.ps1` and in CI**, not in a normal `mvn package`. Otherwise a newer JDK
  with a new warning would keep others from building the project.
- **Every silenced SpotBugs warning has its reason** next to it, in [`spotbugs-exclude.xml`](../spotbugs-exclude.xml).
- **Biome instead of ESLint:** the type-aware rules of ESLint do not support TypeScript 7 yet.
- **Biome only checks.** It does not format, because that would change almost every line and hide the real history.
- **No Checkstyle and no PMD in the build.** PMD found only matters of taste, and every extra tool has to be maintained.

## 4. Later, when there is a reason

| Step | When |
|---|---|
| Remove the versions under `overrides` in `extension/package.json` | When Mocha, c8 and vsce ask for fixed versions themselves |
| The tests in a real VS Code in CI | When there is a package for Linux or macOS |
| Split `DatabaseSession` or `TableKeys` | Only when one of them gets a new task (reasons in `cleanup-plan.md`) |
