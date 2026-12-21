# Upstream refresh — 2026-12-21

Based on main at `819a1bc2` after PR #83. This refresh carries the unpublished 2026-12-15 work
(tsgo 0.78.0, Effect 4.2.1, WebStorm 2026.2.6/2026.3.1) forward and moves it to the targets
recorded at the 2026-12-21 kickoff. The [reference inventory](docs/reference-sources.md) records the
full detached source pins. Counts compare main's pins to those commits.

| Reference | Main pin | Current | Commits | Changed paths | Decision |
| --- | --- | --- | ---: | ---: | --- |
| Effect tsgo | 5b64c147 | 925aef92 (`@effect/tsgo@0.79.0`) | 38 | 970 | Update schema, completion, probes, tsrs discovery and resolver tests |
| Effect v4 | 61f5f286 | aa180fa0 (main; npm `latest` is 4.2.1) | 254 | 932 | Validate runtime keys and wire behavior against published 4.2.1 |
| VS Code extension | 64631d41 | 64631d41 | 0 | 0 | No debugger or instrumentation change |
| Zed extension | 0c4f302c | 0c4f302c | 0 | 0 | No launcher change |
| Language service | cb91d700 | cb91d700 | 0 | 0 | No historical schema change |
| IntelliJ template | a283cf8f | a283cf8f | 0 | 0 | No scaffolding change |

Kickoff targets: `@effect/tsgo` `latest` 0.79.0 (tag `925aef92`, published 2026-12-19), `effect`
`latest` 4.2.1 (tag `97bb35b0`), `typescript` `latest` 7.1.2 (git head `715a8bf8`), WebStorm
2026.2.7 (`262.13339.20`) and 2026.3.2 (`263.9005.87`), IntelliJ IDEA Ultimate 2026.3.2
(`263.9005.84`).

## Compiler and runtime

### tsgo 0.78.0 → 0.79.0

- **Stable TypeScript moved to 7.1.2.** `lib/upstream.json` stays schema 5. The `latest` tag is now
  TypeScript 7.1.2, shipped only as `lib/tsc`. Upstream keeps the newest release of the previous
  minor line next to it (tsgo #1220), so TypeScript 7.0.2 stays as an untagged component under
  `artifacts/typescript/7.0.2/`. Managed selection already treats untagged components as
  candidates and matches exact git heads, so workspaces on either stable minor resolve without a
  resolver change. Two regression tests now model that package shape. All seven platform tarballs
  carry identical TypeScript metadata. Linux ARM still ships no tsrs or tsgolint.
- **tsrs 7.1.0** is the new `latest` and targets TypeScript 7.1.2. tsrs 7.1.0-rc.5 targets 7.1.1-rc.
  The plugin's version ordering already puts a release after its prereleases, and it reads the
  ported TypeScript version from `components.tsrs`.
- **Two new default suggestions with rewrites**, bringing completion to 160 rule names:
  `optionMatchToCombinator` (`Option.getOrNull`, `getOrUndefined`, `getOrElse`, `toArray`) and
  `optionMatchBooleanToPredicate` (`Option.isSome`, `isNone`, `exists`). The bundled schema is the
  unmodified 0.79.0 `schema.json`. Its Effect fragment only adds those two rules. The tsconfig part
  was regenerated upstream and no longer carries `x-intellij-html-description`.
- **`missingPipeableSignature` no longer flags `effect/ui` components** (tsgo #1232). A probe
  workspace gets TS377101 on an exported `Html.component(...).make(...)` from the 0.78.0 `lib/tsc`
  and not from 0.79.0. Both still report a locally declared two-parameter arrow function. The
  plugin only displays server output, so nothing changes in the plugin.
- Other server fixes (`missedPipeableOpportunity` argument order, `allOfMapToForEach` after a bare
  pipe step, versioned tsrs outside the npm package) live in the server. Oxlint 1.98.0,
  tsgolint 7.1.2000 and the Vite+ 1.11.x profiles remain upstream responsibilities.

### Carried from the 2026-12-15 work (tsgo 0.76.0 → 0.78.0)

The npm schema added two rules (158). The server owns the fixes for incremental diagnostics,
configuration directory substitution, process.env writes, constant zipWith operands and pipe
inference. Rollback protection stays in place for older servers and other unsafe edits. Layer graphs still
use encoded hover links. Compiler discovery reads the tsrs → TypeScript mapping from the manifest.

### Effect

Effect 4.2.1 resolves to `97bb35b0` and is still npm `latest`. The source pin follows main to
`aa180fa0`. Path-scoped across `1d63cd58..aa180fa0`, `devtools/`, `Metric.ts`, `Fiber.ts`,
`Context.ts`, `internal/core.ts` and `internal/context.ts` are unchanged. `Tracer.ts` adds
`Tracer.ignoreError`, which only affects the OTLP and OpenTelemetry exporters. `internal/effect.ts`
gives fibers identity equality. Neither is released yet, and neither changes the DevTools protocol or the
private keys the instrumentation reads. The injected runtime probe passes on 4.0.0-rc.112,
4.0.0-rc.115, 4.0.1, 4.0.5, 4.1.2, 4.2.0 and 4.2.1.

## Build targets

WebStorm 2026.2.7 (`262.13339.20`) is the compile target. WebStorm 2026.3.2 (`263.9005.87`) and
IntelliJ IDEA Ultimate 2026.3.2 (`263.9005.84`) are the verifier targets. Gradle 9.9.4 matches the
wrapper. Jackson Databind 2.23.1 came in with PR #83. Kotlin 2.5.0 targets API and language level
2.4 for the 262 runtime.

## Repository transfer (#25)

The repository moved from `kriegcloud` to `beep-effect` on 2026-12-21, before this PR was opened,
while no PRs were open and main's required checks were green. Evidence:

- `beep-effect/effect-jetbrains-plugin` keeps repository ID `1187543628` and main
  `819a1bc26e57d68bf6ed25f37a1fc95283efd4cd`. The old URL redirects.
- Ruleset `main-protection` (`19696424`) still requires `Build Plugin`, `Test (ubuntu-latest)`,
  `Test (macos-latest)`, `Test (windows-latest)` and `Verify Plugin`. The transfer dropped its
  repository-admin bypass actor, which was restored to match the pre-transfer baseline.
- Merge settings, Actions policy (all actions, no SHA pinning, read-only default token), secret
  scanning and push protection match the baseline. Actions secrets, Dependabot secrets,
  environments and webhooks were empty before and after. `beep-effect` has no organization
  rulesets. CodeRabbit and Greptile are installed for all of its repositories.
- `pluginRepositoryUrl` and `docs/publishing.md` name the new home. Marketplace vendor setup (#24)
  is unchanged and still deferred.

The Build workflow's non-required `Release Draft` job has failed on every main push since
2026-12-05. The 0.1.15 draft is bound to `b52857bd`, and `release-assets.py` deliberately refuses
to rebind an untagged draft to a newer commit. It is not a transfer effect and clears when
0.1.16 lands on main.

## Real-binary evidence

Manual editor and debugger checks remain separate. Use the
[smoke checklist](src/test/testData/fixtures/runtime/smoke-app/SMOKE_CHECKLIST.md).

All five LSP lanes passed with workspace `typescript@7.1.2` and `effect@4.2.1` against every Linux
x64 executable in `@effect/tsgo-linux-x64@0.79.0`: `lib/tsc` (7.1.2), the retained 7.0.2, 7.1.0-beta,
7.1.1-rc and 7.2.0-dev.20261217.1 compilers, and tsrs 7.1.0 and 7.1.0-rc.5. Before any fixture
change, the existing lanes also passed unchanged against `lib/tsc` and the retained 7.0.2 compiler.
The new probes apply `Replace with Option.getOrNull` and `Replace with Option.isSome` and prove
neither changes the baseline errors. The stable CLI and LSP agreed on 66 diagnostic occurrences
across five workspaces. Initialize still advertises no `executeCommandProvider`. Healthy completion
returned 44 items. The smoke app type-checks with the 0.79.0 `lib/tsc` and reports the expected
warnings and both new suggestions, with no TypeScript errors.

## Local verification

| Local command or check | Exit | Evidence |
| --- | ---: | --- |
| `./gradlew clean check buildPlugin verifyPlugin testIdeVerifierWebStorm` at `721c73bb` | 0 | 289 tests on 262, 149 on 263, all three verifier targets Compatible |
| `./gradlew qodanaScan` from a clean worktree with a separate project cache | 0 | 0 problems after fixing one `CanBeParameter` finding; Gradle import log 28,609,097 bytes |
| Node LSP matrix, diagnostics CLI, parity tests and instrumentation | 0 | All executables and runtime versions above passed |
| `timeout 150s ./gradlew runIde` / `runIdeVerifierWebStorm` | 0 / 124 | Both loaded Effect TSGO 0.1.16; no SEVERE stack contains a plugin frame |
| `unzip -tq` on the ZIP and its 11 nested JARs | 0 | No archive errors |

The 262 boot's SEVERE entries are platform `LoadingState` and shutdown noise. The 263 boot's are
indexing errors in another project's `node_modules`, blamed on the bundled JavaScript plugin. Neither
boot establishes interactive IDE parity.

### Distribution receipt

The local build at `721c73bb` is `build/distributions/effect-jetbrains-plugin-0.1.16.zip` relative to
the repository root: 5,519,878 bytes, SHA-256
`a94a7a13c11f4345c7cde4d72dcd8e50428e9b230ea80a4e04618879ccc3e2c9`. The descriptor declares
`dev.effect.jetbrains` 0.1.16 for builds 262 through 263.*, and the bundled schema matches the
published 0.79.0 file. The unsigned build was installed with `scripts/install-local-webstorm-plugin.sh`
into the closed WebStorm 2026.3 profile and awaits the interactive smoke checklist.
