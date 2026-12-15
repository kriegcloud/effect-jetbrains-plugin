# Upstream refresh — 2026-12-15

Based on main at `e379579f` after PR #81. The [reference inventory](docs/reference-sources.md)
records the full detached source pins. Counts compare the previous pins to those commits.

| Reference | Previous | Current | Commits | Changed paths | Decision |
| --- | --- | --- | ---: | ---: | --- |
| Effect tsgo | 5b64c147 | fa7d89b8 | 21 | 862 | Update schema, completions, tsrs discovery and native probes |
| Effect v4 | 61f5f286 | 1d63cd58 | 153 | 632 | Validate runtime keys and wire behavior against published 4.2.1 |
| VS Code extension | 64631d41 | 64631d41 | 0 | 0 | No debugger or instrumentation change |
| Zed extension | 0c4f302c | 0c4f302c | 0 | 0 | No launcher change |
| Language service | cb91d700 | cb91d700 | 0 | 0 | No historical schema change |
| IntelliJ template | a283cf8f | a283cf8f | 0 | 0 | No scaffolding change |

## Compiler and runtime

The tsgo pin matches the 0.78.0 release. The npm schema adds two rules, bringing completion
to 158 names. The server owns the fixes for incremental diagnostics, configuration directory
substitution, process.env writes, constant zipWith operands and pipe inference. Keep rollback
protection for older servers and other unsafe edits. Layer graphs still use encoded hover links.

All seven platform packages have matching schema 5 metadata. Stable TypeScript 7.0.2 keeps
git head `2bd066d87f5bafd315be9f40889d0a60b9e58e0b`. The other TypeScript builds are
7.1.0-beta, 7.1.1-rc and 7.2.0-dev.20261210.1. The 7.1.0-rc.3 tsrs artifact targets
TypeScript 7.1.1-rc. Compiler discovery must read that mapping. Managed server selection
continues to require exact TypeScript git heads. Vite+ and Oxlint compatibility profiles and
the tsrs lint hook remain upstream responsibilities.

Effect 4.2.1 resolves to `97bb35b0`. The release exports an internal monotonic clock helper.
The newer source pin includes additional Context and fiber changes. Neither delta changes
the DevTools protocol, Metric.ts or Tracer.ts. The injected runtime probe passes on
4.0.0-rc.112, 4.0.0-rc.115, 4.0.1, 4.0.5, 4.1.2, 4.2.0 and 4.2.1.

## Build targets

WebStorm 2026.2.6 (262.13037.23) is the compile target. WebStorm 2026.3.1 (263.8311.213)
replaces the RC. IDEA Ultimate 2026.3.1 (263.8311.190) stays pinned. Gradle 9.9.4 matches
the merged wrapper. Jackson Databind advances to 2.23.1. The other catalog dependencies
and plugins already match their published releases. Kotlin 2.5.0 targets API and language
level 2.4 for the 262 runtime.

Manual editor and debugger checks remain separate. Use the [smoke checklist](src/test/testData/fixtures/runtime/smoke-app/SMOKE_CHECKLIST.md).

All five LSP lanes passed on all four Linux x64 TypeScript executables and all three tsrs
executables (beta.tsrs7, rc.1 and rc.3). The stable CLI and LSP agreed on 64 diagnostic
occurrences across five workspaces. The pipe fixture preserves the untyped expression
and applies the explicitly typed rewrite in one pass without rollback. The new probes
also check the Tool.EmptyParams fix and a configDir-scoped override.

## Local verification

Gradle check passed with 287 tests on 262 and the additional 263 task passed with 149.
Plugin Verifier rated all three pinned IDE builds Compatible. Both 90-second Xvfb launches
logged Effect TSGO 0.1.16 in the loaded plugin list. The 262 sandbox logged an IDE
JreHiDpiUtil preload error during UI bootstrap. No plugin frame appeared in that stack.
The 263 launch did not reproduce it. Neither launch establishes interactive IDE parity.

The remaining Gradle deprecations originate in Kover's configuration visibility calls and
the IntelliJ Platform instrumentation task's use of Ant. Recheck those plugins before
a Gradle major upgrade.

### Distribution receipt

The local test build at `2c8d842` is `build/distributions/effect-jetbrains-plugin-0.1.16.zip`
relative to the repository root. The rebuilt ZIP is 5,574,345 bytes with SHA-256
`7ccae1ab22f2dfe38f70c13f2cc58e32d0e99a243d4eb40e10b6eb3b480cb3c4`.
Archive integrity checks passed for the ZIP and all 11 nested JARs. The descriptor
declares `dev.effect.jetbrains` 0.1.16 for builds 262 through 263.* and the bundled
schema matches the published 0.78.0 file. The build is unsigned and awaits manual
installation and interactive testing.

| Local command or check | Exit | Evidence |
| --- | ---: | --- |
| `./gradlew clean check buildPlugin verifyPlugin testIdeVerifierWebStorm` | 0 | All three verifier targets compatible |
| `./gradlew check testIdeVerifierWebStorm buildPlugin` | 0 | Both suites passed after SDK test cleanup with no Kotlin compiler warnings |
| `./gradlew qodanaScan` with separate host project cache | 0 | Fresh checkout, successful Gradle import (28,643,906-byte log), zero SARIF results |
| Node LSP, diagnostics CLI, parity tests and instrumentation | 0 | All native targets and runtime versions above passed |
| Release workflow Python tests | 0 | 16 passed |
| `timeout 90s` for each sandbox launch | 124 | Both reached plugin loading before the time limit |
| `unzip -tq` | 0 | No archive errors |
