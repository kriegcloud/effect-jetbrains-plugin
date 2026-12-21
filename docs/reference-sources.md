# Reference Sources

This repository uses local clones under `.repos/` for research and upstream-parity work. The clones
are intentionally git-ignored and are **not** part of the publication-ready source tree. They are
plain `git clone`s, not subtrees or submodules, so they can be refreshed without touching plugin
history.

| Reference | Upstream | Local path (git-ignored) | Revision checked (2026-12-21) | How it is used |
| --- | --- | --- | --- | --- |
| Effect tsgo | https://github.com/Effect-TS/tsgo | `.repos/effect-tsgo-upstream` | `925aef92d55e9a6c2a84f64927d808f685a6c74e` | Native `@effect/tsgo` LSP behavior, platform-package layout and metadata, diagnostics, code actions, and Layer Mermaid transport |
| Effect v4 | https://github.com/Effect-TS/effect | `.repos/effect-v4` | `aa180fa07c5cd48ba38108ac46fde8aeb31eecb6` | Effect v4 corpus and authoritative DevTools, tracer, metrics, fiber, and context runtime shapes |
| Effect VS Code extension | https://github.com/effect-ts/vscode-extension | `.repos/effect-vscode-extension` | `64631d41a75770149361703581e923cf6971d5f4` | Runtime DevTools, metrics, tracer, debugger, and injected-instrumentation reference |
| Zed Effect tsgo extension | https://github.com/RATIU5/zed-effect-tsgo | `.repos/effect-zed-tsgo-extension` | `0c4f302c861359b4f9d23f58ac146101030c6229` | Native launch, executable discovery, workspace configuration, and lifecycle reference |
| Effect language service | https://github.com/Effect-TS/language-service | `.repos/effect-language-service` | `cb91d700a10e86de46d57b94261d4dcc9c92fc20` | Historical diagnostic and schema comparison; the current experience is embedded in `@effect/tsgo` |
| IntelliJ Platform Plugin Template | https://github.com/JetBrains/intellij-platform-plugin-template | `.repos/intellij-platform-plugin-template` | `a283cf8f1c6c8151243f336f426e1f7fc866052c` | Gradle, signing, publishing, verifier, Qodana, and release scaffolding reference |

Effect v4 development previously lived in `Effect-TS/effect-smol`; the full history and current v4
work now live in `Effect-TS/effect`. The VS Code extension's v4 support uses private `~effect/*`
runtime keys while emitting the established domain shapes, so it is a parity signal rather than an
independent wire-schema authority.

## Refreshing the local clones

```bash
set -eu
mkdir -p .repos

checkout_reference() {
  remote="$1"
  directory="$2"
  revision="$3"

  if [ ! -d "$directory/.git" ]; then
    git clone --filter=blob:none --no-checkout "$remote" "$directory"
  fi

  git -C "$directory" remote set-url origin "$remote"
  git -C "$directory" config remote.origin.fetch '+refs/heads/*:refs/remotes/origin/*'
  if [ "$(git -C "$directory" rev-parse --is-shallow-repository)" = "true" ]; then
    git -C "$directory" fetch --unshallow --prune --tags origin
  else
    git -C "$directory" fetch --prune --tags origin
  fi
  git -C "$directory" checkout --detach "$revision"
  test "$(git -C "$directory" rev-parse HEAD)" = "$revision"
}

checkout_reference https://github.com/Effect-TS/effect.git \
  .repos/effect-v4 aa180fa07c5cd48ba38108ac46fde8aeb31eecb6
checkout_reference https://github.com/effect-ts/vscode-extension.git \
  .repos/effect-vscode-extension 64631d41a75770149361703581e923cf6971d5f4
checkout_reference https://github.com/RATIU5/zed-effect-tsgo.git \
  .repos/effect-zed-tsgo-extension 0c4f302c861359b4f9d23f58ac146101030c6229
checkout_reference https://github.com/Effect-TS/tsgo.git \
  .repos/effect-tsgo-upstream 925aef92d55e9a6c2a84f64927d808f685a6c74e
checkout_reference https://github.com/Effect-TS/language-service.git \
  .repos/effect-language-service cb91d700a10e86de46d57b94261d4dcc9c92fc20
checkout_reference https://github.com/JetBrains/intellij-platform-plugin-template.git \
  .repos/intellij-platform-plugin-template a283cf8f1c6c8151243f336f426e1f7fc866052c
```

The full-history fetch makes recorded commits available even after the default branch advances.
Each checkout stays detached so it cannot silently move. Inspect and validate new upstream commits
before replacing all six revision arguments and table entries together. Do not use `git pull` for
these pinned references.

The pre-existing `.repos/effect-tsgo` directory is not a reference clone and is left untouched. Use
`.repos/effect-tsgo-upstream` when building an unpublished local canary.

## Canary Notes

### December 21, 2026

The source pin matches `@effect/tsgo@0.79.0`. Its `lib/upstream.json` stays schema 5, but stable
TypeScript moved: the `latest` tag is now TypeScript 7.1.2 (git head
`715a8bf8d11b6ffac48be74167ea8caefa09e7a7`), shipped only as `lib/tsc`. Upstream now keeps the
newest release of the previous minor line next to it (tsgo #1220), so TypeScript 7.0.2 (git head
`2bd066d87f5bafd315be9f40889d0a60b9e58e0b`) remains as an untagged component under
`artifacts/typescript/7.0.2/`. Beta (7.1.0-beta), rc (7.1.1-rc), and next (7.2.0-dev.20261217.1)
keep their artifact directories. All seven platform tarballs carry identical TypeScript tags,
components, and git heads, and each ships five compiler executables (`lib/tsc` plus four
artifacts); Linux ARM still omits tsrs and tsgolint. tsrs 7.1.0 (`latest`) targets TypeScript 7.1.2, and tsrs
7.1.0-rc.5 targets 7.1.1-rc. Managed selection already treats untagged components as candidates and
matches exact git heads, so workspaces on either stable minor resolve without a resolver change.
Runtime fixtures move to `typescript@7.1.2` and stay on `effect@4.2.1`. See
[the refresh report](../UPSTREAM_REFRESH_REPORT.md) for the release and source deltas.

## Earlier canaries

### December 15, 2026 (`@effect/tsgo` 0.78.0)

The source pin matches `@effect/tsgo@0.78.0`. All seven platform tarballs share a schema 5
manifest. Linux ARM ships four compiler executables. The other six include tsrs and tsgolint
as well. Stable TypeScript remains 7.0.2. Both tsrs 7.1.0-rc.1 and 7.1.0-rc.3 target
TypeScript 7.1.1-rc according to `components.tsrs`. See [the refresh report](../UPSTREAM_REFRESH_REPORT.md)
for the release and source deltas. Runtime fixtures use `effect@4.2.1` (tag `97bb35b0`).

### Published `@effect/tsgo` 0.76.0

The tsgo pin matches the npm release tag. Schema 5 now includes the TypeScript
7.1.1-rc profile and tsrs 7.1.0-beta.tsrs9. The stable compiler remains TypeScript
7.0.2. Effect’s latest release remains 4.2.0. The Effect reference includes
subsequent development on main. See the refresh report for the pipe inference case.


### Published `@effect/tsgo` 0.74.3

The December 3 refresh used the `@effect/tsgo@0.74.3` release tag and source pin
`a979877e4e5797326e69b9d4c53a32f95ed93982`. Upstream `main` was one commit ahead at the check
(`9c964e34`, the unpublished 0.74.4 version commit). The published linux-x64 package was inspected
directly:

- `lib/upstream.json` remains **schema 5**. Stable TypeScript is `7.0.2`, git head
  `2bd066d87f5bafd315be9f40889d0a60b9e58e0b`; beta is `7.1.0-beta`,
  `3e9236361fa97a9e6c685f4833ac457ae2d8c50a`; next is `7.1.0-dev.20261201.1`,
  `a2287367ffd18bd8931e94d4d2be06414da73cc8`.
- Stable ships only as `lib/tsc` (27,050,144 bytes, mode `0755`, SHA-256
  `5fd6ff74cd0d72e37795755564749cbac10c600d5750b9d168b0da52b74a2866`), with 108 declaration
  files beside it. Beta and next keep `artifacts/typescript/<version>/tsc` and adjacent standard
  libraries.
- Managed selection reads only the `typescript` component, so the resolver needs no change.

| Component | Version | Dependencies | gitHead |
| --- | --- | --- | --- |
| `typescript` (`latest`) | `7.0.2` | provider `typescript-go` | `2bd066d87f5bafd315be9f40889d0a60b9e58e0b` |
| `typescript` (`beta`) | `7.1.0-beta` | provider `typescript` | `3e9236361fa97a9e6c685f4833ac457ae2d8c50a` |
| `typescript` (`next`) | `7.1.0-dev.20261201.1` | provider `typescript` | `a2287367ffd18bd8931e94d4d2be06414da73cc8` |
| `oxlint-tsgolint` | `7.0.2006` | typescript 7.0.2 | `420f4f134c4802af98780e3dc413f3452d53fe45` |
| `oxlint-tsgolint` (`latest`) | `7.0.2009` | typescript 7.0.2 | `dd617d51d187882176a4e8cc7b9efdcd2a0d9e5e` |
| `oxlint` | `1.93.0` | not specified | `7d8e1f4953a694e9705117f674933925142ed457` |
| `oxlint` | `1.94.0` | not specified | `229b69bf10a9c876f84287123fdf9d5e0747c96b` |
| `oxlint` | `1.95.0` | not specified | `846e62abbbf7c646844a4b8729210dbe2317f5c7` |
| `oxlint` (`latest`) | `1.96.0` | not specified | `0601085d91bc88dc2427cac98de5947d074a9ca7` |
| `tsrs` | `7.1.0-beta.tsrs2` | TypeScript 7.1.0-beta | `b12862d0636c21a98d53d01c6b29570ef5f604e7` |
| `tsrs` | `7.1.0-beta.tsrs4` | TypeScript 7.1.0-beta | `fd57202e5dedb2124c46bbb2c90938c1647b12ea` |
| `tsrs` (`latest`) | `7.1.0-beta.tsrs7` | TypeScript 7.1.0-beta | `01c2f95b5dae841cd39be5257d92fbb9d3b3562e` |

Seven compatibility profiles remain: Oxlint 1.94.0–1.96.0 and Vite+ 1.6.0–1.8.0. Since 0.72.0,
Vite+ 1.7.0 and later lint with tsrs, so the package ships one tsrs build per Vite+ pin. Rust and
lint executables remain upstream-managed package contents.

### tsrs version scheme

tsrs changed its version scheme after `0.25.0-ts7.1.0-beta`: releases are now
`<typescript version>.tsrs<build>` (`7.1.0-beta.tsrs2` through `7.1.0-beta.tsrs9` on npm at the
check). The `artifacts/tsrs/<version>/` directories and the `@tsrs/<platform>` package versions
follow it. Plugin versions through 0.1.13 read the TypeScript version only from the old `-ts<version>`
suffix, so `Use tsrs (TypeScript 7.1) for WebStorm TypeScript` found no tsrs in a workspace with
`@effect/tsgo` 0.68 or later, or with a current `tsrs` package. Version 0.1.14 reads both schemes and
picks the highest build number.

The packaged `7.1.0-beta.tsrs7` executable is 43,489,856 bytes, mode `0755`, SHA-256
`e478e2284bcb7910a514f146f519b749a89dc4c206869fe2aaaeef55030cb4d0`. It reports
`Version 7.1.0-beta+effect-tsgo.0.74.3 (tsrs 7.1.0-beta.tsrs7, microsoft/TypeScript@3e9236361fa9)`.
It is not a managed selection for the Effect server.

### Rules and options since 0.67.4

The release contains 155 source rules, 8 more than 0.67.4; no names were removed or renamed, and
`schema.json` gained those eight rule entries, a `referencesDefinition` entry in the top-level
`allOf`, and a required `path` on `references` items. All are in directive completion. Three are
suggestions by default: `flatMapMapToZipWith` and `flatMapProvideServiceToProvideServiceEffect`
(with quick fixes) and `onExitFailureToOnError` (no rewrite). Five are off by default:
`forLoopPushToForEach`, `missingConcurrencyOption`, `promiseAllInEffect`, `promiseRaceInEffect`, and
`sqlTaggedRowTypeToSqlSchema` (Effect v4 only).

Since 0.68.0, 27 rules compute their rewrite only when the editor asks for code actions. The
`fix-all` lane, which requests and merges those actions, passes unchanged.
`internal/rules/new_schema_class.go` did not change, so the plugin's `newSchemaClass` guard is
still needed.

All five verifier lanes (`healthy`, `failing`, `new-diagnostics`, `diagnostic-directives`, `fix-all`)
pass against `lib/tsc` (7.0.2), `artifacts/typescript/7.1.0-beta/tsc`, and
`artifacts/tsrs/7.1.0-beta.tsrs7/tsrs`, with workspace `typescript@7.0.2` and `effect@4.2.0`.
New fixture cases apply `Replace with Effect.zipWith` (`flatMapMapToZipWith`) and expect
`onExitFailureToOnError` with suppression actions only. Initialize advertises inlay hints,
semantic tokens, and pull diagnostics, with no `executeCommandProvider`. Layer Mermaid remains
encoded-hover transport.

### `missingPipeableSignature` and `effect/ui` components

`missingPipeableSignature` (off by default) reports every exported value whose type has a call
signature with two or more fixed parameters and no matching data-last overload. It does not look
at what the value is. An `effect/ui` component (`Html.component(...).make(...)`, Effect 4.2.0) is a
callable object with the signature `(h, options) => View.Child`, so a workspace that enables the
rule gets the diagnostic on every exported component. `tsc --noEmit` from the 0.74.3 package reports
the same error (TS377101) outside the IDE, so the plugin shows what the server sends and has
nothing to correct. The rule is unchanged between 0.67.4 and upstream `main` at the check.

Resolved upstream in 0.79.0 (tsgo #1232): the rule now skips exported values whose call signature
another file declares. A probe workspace with `effect@4.2.1`, `typescript@7.1.2`, and the rule set
to `warning` gets TS377101 on an exported `Html.component(...).make(...)` from the 0.78.0 `lib/tsc`
and not from the 0.79.0 `lib/tsc`. Both still report a locally declared two-parameter arrow function.

### Effect v4 4.2.0

The fixtures use the published `effect@4.2.0`. Its release tag and the December 3 source pin resolve to `b16fde22dd9ade441a56c0b05006b171cf3a31a8` (556 commits after 4.1.2). The December 5 reference is 77 commits ahead at `61f5f286`. 4.2.0 adds the
`effect/ui` modules, which the plugin does not read.

Across the delta the four files under `packages/effect/src/devtools` are unchanged, so the JSON
wire shape decoded by the plugin is unchanged. `Fiber.ts`, `Context.ts`, `Metric.ts`, `Tracer.ts`,
`internal/core.ts`, and `internal/effect.ts` changed. The real-runtime instrumentation lane, which
reads the current-fiber and Context private keys, passes on `4.0.0-rc.112`, `4.0.0-rc.115`, `4.0.1`,
`4.0.5`, `4.1.2`, and `4.2.0`, so the instrumentation needs no change. These results do not
establish paused-session IDE parity.

### Other references

The IntelliJ Platform Plugin Template moved nine commits to its 2.7.0 release: IntelliJ Platform
Gradle Plugin 2.20.1 and Gradle wrapper 9.9.2 (this repository already has 2.20.1 and 9.9.3), a
newer IDEA target, the removal of a bundled-plugin test dependency this repository never had, and
`archive: false` on the distribution upload, not adopted here because a later job downloads the
artifact by name. The VS
Code and Zed extensions and the language service did not move; their recorded pins equal their
upstream HEAD at the 2026-12-03 check.
