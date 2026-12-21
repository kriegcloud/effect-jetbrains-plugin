# Development Guide

## Repository Layout

Use these top-level docs as the main entry points:

- [README](../README.md)
  - public landing page and Marketplace-description source
- [docs/README](README.md)
  - canonical long-form user documentation
- [Publishing](publishing.md)
  - Marketplace release process, owner setup, signing, and first-upload checklist
- [Reference sources](reference-sources.md)
  - upstream reference repos and canary provenance
- [specs/README](../specs/README.md)
  - implementation spec package and handoff history

## Core Commands

```bash
./gradlew build
./gradlew test
./gradlew check
timeout 90s ./gradlew runIde
timeout 90s ./gradlew runIdeVerifierWebStorm
./gradlew verifyPlugin
```

`runIde` boots the sandbox on the stable compile target (`platformVersion`), while
`runIdeVerifierWebStorm` boots it on the pinned WebStorm GA (`pluginVerifierWebStormVersion`).
A `timeout`-bounded boot kills Gradle but leaves the sandbox IDE's lock files behind
(`.intellijPlatform/sandbox/effect-jetbrains-plugin/<build>/{config,config_*}/.lock` and
`{system,system_*}/.port`). The next headless IDE run, such as `buildSearchableOptions`, then fails
with `DirectoryLock$CannotActivateException` / exit code 6. Confirm no sandbox IDE process is running
and delete those files before the release command. Every sandbox boot also gets its own
`XDG_CONFIG_HOME` under `build/sandbox-xdg/config`, so the IDE's `plasmashell --version` desktop
probe cannot touch the host Plasma configuration.
Plugin Verifier targets WebStorm stable `262.13339.20`, WebStorm 2026.3.2 `263.9005.87`, and
IntelliJ IDEA Ultimate 2026.3.2 `263.9005.84` (`pluginVerifierIntelliJIdeaVersion`). The declared
`gradleVersion` matches the `9.9.4` wrapper.

Verifier pins must track the current release: bundled libraries can change within a platform line.
The move to `263.4732.x` exposed lsp4j 1.0.0's `Diagnostic.getMessage()` return-type change from
`String` to `Either<String, MarkupContent>`, which broke 0.1.6 diagnostic highlighting despite the
existing `263.*` compatibility range. Version 0.1.7 resolves diagnostic message getters/setters
reflectively, with unit cases for both shapes. Keep the stable compile target and exercise both
262 and 263 compatibility when changing these accessors. Version 0.1.11 completed the
`LspServer*` → `LspClient*` migration (#26): the integration now implements
`LspIntegrationProvider`, starts an `LspClient`, and uses `ProjectWideLspClientDescriptor`.
Keep exercising both 262 and 263 when changing this integration.

All sandbox `RunIdeTask` instances use `build/sandbox-xdg/config` as `XDG_CONFIG_HOME`, so the
platform's `plasmashell --version` desktop probe does not try to write the host Plasma configuration
when the host home is read-only.

The repository also carries a real-binary probe script for `@effect/tsgo`:

```bash
node scripts/verify-real-tsgo-lsp.mjs --binary /path/to/native/tsc
node scripts/verify-real-tsgo-lsp.mjs --binary /path/to/native/tsc --only new-diagnostics
node scripts/verify-real-tsgo-lsp.mjs --binary /path/to/native/tsc --only diagnostic-directives
node scripts/verify-real-tsgo-lsp.mjs --binary /path/to/native/tsc --only fix-all
```

The verifier copies its fixtures to temporary directories and installs the validated
`typescript@7.1.2` package (`gitHead` `715a8bf8d11b6ffac48be74167ea8caefa09e7a7`) plus
`effect@4.2.1`. The recorded published native target is `@effect/tsgo@0.79.0`. It does not
install `@effect/language-service`: that string is the `compilerOptions.plugins[].name` consumed by
the language service already compiled into `@effect/tsgo`.

The `fix-all` lane mirrors the plugin's "Fix all '…' problems in file" pipeline against the real
binary: it pulls the fixture's diagnostics, sends every `missingStarInYieldEffectGen` diagnostic in a
single `textDocument/codeAction` request, checks that the server links one codemod per diagnostic
under a shared title, applies the merged edits, and confirms the rule clears while an unrelated
`floatingEffect` finding survives.

The new cases check `obsoleteSchemaImport` warning severity and suppression-only actions, apply
`preferSucceedSomeOrNone` / `allOfMapToForEach` edits and verify that the findings clear without new
errors, and enable default-off `schemaSync` for exactly one line. The 0.48.1 cases also apply the
`catchIfTagToCatchTag` / `flatMapIgnoredParamToAndThen` edits, expect one rewrite-free
`catchRefailToTapError` suggestion, and expect `unstableApiUsage` / `experimentalApiUsage` warnings
that name a local `@stability`-tagged export as `module#exportName`. The 0.54.1 cases apply the
`effectSleepZeroToYieldNow` / `flatMapToTap` edits (`Replace with Effect.yieldNow` /
`Replace with Effect.tap`), expect the default-on `schemaClassMissingBrand` suggestions,
`schemaClassObjectLiteral` warning, and `errorPayloadShadowsName` suggestion, and enable
`preferEffectArray`, `preferEffectRecord`, and `preferSchemaTaggedError` through the tsconfig
`diagnosticSeverity` option. The fixture enables `apiStabilityLeak` with
`// @effect-diagnostics apiStabilityLeak:warning`. All four rules report warnings with suppression
actions only.
The 0.67.4 cases apply `Replace with Effect.as` (`mapConstToAs`) and
`Replace with Effect.flatten` (`flatMapIdentityToFlatten`). The 0.74.3 cases apply
`Replace with Effect.zipWith` (`flatMapMapToZipWith`) and expect `onExitFailureToOnError` with
suppression actions only. The rule-name snapshot at
`src/test/testData/tsgo/rule-names-0.79.0.json` comes from release tag `925aef92`; a Kotlin test checks
completion against all 160 names. The 0.78.0 probes apply `Tool.EmptyParams`, check a
`${configDir}` override for `noStaticLayerOnService`, and verify that only the explicitly
typed empty-array fallback converts to a pipe. The 0.79.0 probes apply `Replace with
Option.getOrNull` (`optionMatchToCombinator`) and `Replace with Option.isSome`
(`optionMatchBooleanToPredicate`). All five lanes also pass against the retained TypeScript 7.0.2
compiler, the packaged beta compiler, and tsrs with workspace TypeScript 7.1.2 and Effect 4.2.1. tsrs can be tried through `MANUAL` mode; managed selection remains unchanged.

The runtime companion probe exercises the plugin's actual injected instrumentation:

```bash
node scripts/verify-instrumentation.mjs
node scripts/verify-instrumentation.mjs --effect 4.2.1
```

By default it installs exact Effect `4.0.0-rc.112`, `4.0.0-rc.115`, `4.0.1`, `4.0.5`, `4.1.2`, `4.2.0`, and `4.2.1` in separate temporary
workspaces copied from [`smoke-app`](../src/test/testData/fixtures/runtime/smoke-app/). It checks
inner-to-outer span stacks, source locations, pause-on-defect reveal state, current/alive fibers,
and interruption. Structural controls exercise legacy v3/older-v4 fields and cache precedence;
the real rc.115, 4.0.1, 4.0.5, 4.1.2, 4.2.0, and 4.2.1 negative controls prove the removed fields are absent. The fixture imports
DevTools from `effect/devtools`; for releases that predate that path (before rc.118) the verifier
rewrites its temporary copy to `effect/unstable/devtools`. The `--effect` option takes
a comma-separated list of exact versions. Network access to npm is required; Node 22+ supplies the
global WebSocket used by the runtime fixture.

The same fixture app pins `effect@4.2.1` and `typescript@7.1.2` for manual smoke, with
`index.mjs` (DevTools client, nested spans, metrics, periodic failures, defect loop, and an
interruptible `Effect.never` fiber), `example.ts`, and
[`SMOKE_CHECKLIST.md`](../src/test/testData/fixtures/runtime/smoke-app/SMOKE_CHECKLIST.md). To run it:

```bash
cd src/test/testData/fixtures/runtime/smoke-app
npm install --no-package-lock
npm start
```

Start the IDE's DevTools server on port `34437` first. For paused-session evidence, follow the
checklist's Node.js debug configuration and source-reveal steps. Node assertions and wire probes
do not replace the human editor/debugger pass; record that evidence before updating the parity
matrix.

Upstream `diagnostics --list-files` reports per-file Effect detection/support metadata. The upstream
rule metadata now marks `genericEffectServices` v3-only and `schemaSyncInEffect` v3 + v4, moves
`unsafeEffectTypeAssertion` to `correctness`, and keeps `schemaSync` off by default (the effect-native
preset enables it at warning). Oxlint and tsgolint remain upstream-managed package contents only;
the IDE does not configure or run them independently.

## Qodana

Run from a clean checkout without local IDE settings. Give the host Gradle invocation its
own project cache, as in CI, so the container can acquire its file hash lock.

```bash
./gradlew qodanaScan --no-configuration-cache --project-cache-dir="$(mktemp -d)"
```

A local IDE `.idea/` directory makes the Qodana container open the project without a Gradle import,
silently analysing no Kotlin and reporting 0 problems.
Confirm that `build/qodana/results/log/gradle-import.log` is non-empty before accepting a clean scan.

## Documentation Maintenance Rules

- Keep the README plugin-description block short and Marketplace-safe.
- Put detailed setup, usage, and troubleshooting material under `docs/`.
- Keep capability wording aligned with the implementation:
  - `Implemented`
  - `Adapted`
  - `Deferred`
  - `Pending evidence`
- Keep debugger wording as best-effort unless there is recorded paused-session smoke evidence.
- Document the local Mermaid action's published hover fallback (`noExternal=false`,
  `mermaidProvider="mermaid.live"`, caret on a Layer declaration). It opens `.mmd` source;
  rendered preview depends on IDE support and manual IDE smoke remains pending. Qualify only
  the execute-command transport as requiring an unpublished bridge.
- Keep support statements aligned with the current target baseline:
  - WebStorm `2026.2` stable and `2026.3` GA / `262.*`–`263.*`
  - IntelliJ IDEA Ultimate `2026.2`–`2026.3` GA / `262.*`–`263.*`
  - no Community Edition or Android Studio support claims

## Specs And Source Of Truth

The most important implementation references in this repo are:

- [specs/PLAN.md](../specs/PLAN.md)
- [specs/DESIGN.md](../specs/DESIGN.md)
- [specs/RESEARCH.md](../specs/RESEARCH.md)

When docs drift from code, prefer fixing the docs to match shipped behavior unless the review turns
up a genuine implementation bug that should be corrected separately.

## External `@effect/tsgo` Canary

The plugin's managed `LATEST` and `PINNED` modes resolve published npm builds. To exercise unpublished
server patches, clone `Effect-TS/tsgo` outside this repository, build it there, and point
`MANUAL` binary mode at the generated executable:

```bash
git clone https://github.com/Effect-TS/tsgo ../effect-tsgo-canary
(cd ../effect-tsgo-canary && bash _tools/setup-repo.sh --ci && pnpm run build)
```

Use the resulting Effect-patched native binary path in `MANUAL` mode. Current published packages
(0.52.0+) ship the `latest` TypeScript build once, as `lib/tsc`, and the other builds under
`artifacts/typescript/<version>/`; 0.32.0–0.51.x shipped every build under `artifacts/` with
`lib/tsc` as a compatibility copy of `latest`; 0.19.0–0.31.x called their binaries `lib/tsc` and
`lib/tsc-next` (0.26.0 replaced their per-binary JSON metadata with `lib/upstream.json`), and older
source builds may still produce `tsgo`. Version 0.74.3 retains the schema-5 component manifest and
TypeScript provider metadata; since 0.48.0 each compiler needs the `lib.*.d.ts` files shipped
beside it, so point `--binary` at the executable inside an intact extracted package rather than a
lone copied file. This is the route
for validating the `_effectGetLayerMermaid` execute-command bridge before it exists in a published
package. The local action already falls back to decoding the Layer hover's `mermaid.live` `pako:`
link with published servers; testing that path does not require a custom bridge build.

## Current Verification Posture

The current repository posture is intentionally honest:

- build, test, and Plugin Verifier coverage are part of normal validation
- WebStorm sandbox boot is exercised through `runIde`
- some supported-IDE manual editor smoke remains follow-up work
- the [refresh report](../UPSTREAM_REFRESH_REPORT.md) records actual command exits, verifier verdicts,
  sandbox limits, and the provisional distribution receipt; build targets alone are not proof of
  a compatible final artifact
- documentation should not imply a feature is proven beyond the evidence currently in the repo

### Headless diagnostics CLI

Run the published diagnostics CLI fixture check with Node 22+ and network access to npm:

```bash
node scripts/verify-tsgo-diagnostics-cli.mjs
```

The script installs exact `@effect/tsgo@0.79.0`, `typescript@7.1.2`, and `effect@4.2.1`
pins in a temporary workspace, copies all five LSP fixtures, and checks JSON diagnostics against
their known rule counts. It verifies directive suppression and the one-line `schemaSync` opt-in,
then compares every fixture's diagnostic occurrences with a fresh LSP diagnostic pull using
the same installed server. The sorted tuples contain normalized file path, rule name, one-based
line, and severity, preserving duplicate occurrence counts. Absolute/relative paths, path separators,
and diagnostic ordering are normalized; a changed file, count, line, or severity fails parity even
when rule-name sets match. Ordinary TypeScript diagnostics are excluded from this comparison
because the CLI reports only Effect rules. The healthy fixture must report no findings.

It also checks GitHub annotation output once, using the published `--format github-actions`
spelling. Expected diagnostic exit codes are validated against the JSON summary; assertion failures,
invalid output, and process failures fail the check. The temporary workspace is removed on completion.
The runtime CI job first runs `node scripts/tsgo-diagnostic-parity.test.mjs`, including negative
controls for file, occurrence-count, line, and severity mismatches, then runs this alongside
the existing LSP verifier and uploads
`build/reports/runtime/diagnostics-cli.log` with its other probe reports. This is headless CLI/LSP
evidence; manual IDE verification remains a separate check.

## Changelog And Release Notes

`CHANGELOG.md` should track shipped user-visible changes and major documentation shifts that matter
to consumers of the repository. Avoid stuffing it with routine wording edits unless they materially
change user guidance.
