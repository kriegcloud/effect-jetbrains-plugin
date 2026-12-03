# Upstream Refresh Report — 2026-12-03

Branch: `chore/upstream-refresh-2026-12-03`

Plugin release build: `0.1.14`

Refresh targets were fixed on 2026-12-03 at `@effect/tsgo@0.74.3`, `effect@4.2.0`, and the
JetBrains builds below. The tsgo, Effect, and IntelliJ template reference pins moved. Implemented
claims follow the 0.1.14 changelog; the release and installation gates remain separate from
native-binary and runtime evidence.

## Reference inventory

| Reference | Previous pin | Current recorded pin | Commits | Classification |
| --- | --- | --- | ---: | --- |
| Effect tsgo | `bf34a20a49154ceca6ac58b653f36aa4ff405e47` | `a979877e4e5797326e69b9d4c53a32f95ed93982` | 69 | Implement, validate, and document |
| Effect v4 | `506eef143bcc1750ce58920aac1e45da7265d103` | `b16fde22dd9ade441a56c0b05006b171cf3a31a8` | 556 (path-scoped analysis) | Validate runtime; move fixture pins; document |
| Effect VS Code extension | `64631d41a75770149361703581e923cf6971d5f4` | unchanged | 0 | Not applicable |
| Zed Effect tsgo extension | `0c4f302c861359b4f9d23f58ac146101030c6229` | unchanged | 0 | Not applicable |
| Effect language service | `cb91d700a10e86de46d57b94261d4dcc9c92fc20` | unchanged | 0 | Not applicable |
| IntelliJ Platform Plugin Template | `c7c9f997a7e67920efc534202e7ec29684d3b161` | `a283cf8f1c6c8151243f336f426e1f7fc866052c` | 9 | Document; one item reconciled |

The tsgo pin equals tag `@effect/tsgo@0.74.3`; upstream `main` was one commit ahead (`9c964e34`,
the 0.74.4 version commit, not on npm at kickoff). The Effect pin equals tag `effect@4.2.0`. The
template pin equals its `2.7.0` tag and upstream HEAD. The three unchanged pins equal their upstream
HEAD. Effect analysis was restricted to DevTools, tracer, metrics, fiber, context, and
fixture-facing APIs; it is not a repository-wide Effect audit. The recorded pins and
detached-checkout routine are in `docs/reference-sources.md`.

## Delta analysis and decisions

### Effect tsgo

- **Implement (compatibility fix):** tsrs changed its version scheme from `0.25.0-ts7.1.0-beta` to
  `<typescript version>.tsrs<build>`. The package now ships `artifacts/tsrs/7.1.0-beta.tsrs2`,
  `.tsrs4`, and `.tsrs7`, one per Vite+ pin. `EffectTsrsLocator` read the TypeScript version only
  from the old suffix, so `Use tsrs (TypeScript 7.1) for WebStorm TypeScript` found nothing in
  these packages or in a current `@tsrs/<platform>` package. It now reads both schemes and orders
  builds numerically.
- **Implement:** add the eight new rule names to directive completion and replace the release
  snapshot with all 155 names. Suggestions by default: `flatMapMapToZipWith`,
  `flatMapProvideServiceToProvideServiceEffect` (both with quick fixes), `onExitFailureToOnError`
  (no rewrite). Off by default: `forLoopPushToForEach`, `missingConcurrencyOption`,
  `promiseAllInEffect`, `promiseRaceInEffect`, `sqlTaggedRowTypeToSqlSchema`. No rule was removed
  or renamed.
- **Implement:** replace the bundled `tsconfig.json` schema with the 0.74.3 `schema.json`
  (SHA-256 `3f03d24754097af0fc712f1fa09ee8f2cc3c8d3cf27cafcbcd024dc23d4b2a81`). It adds the
  eight rule entries, a `referencesDefinition` entry in the top-level `allOf`, and a required
  `path` on `references` items.
- **Implement and validate:** pin real-binary fixtures to 0.74.3 / Effect 4.2.0, retaining
  TypeScript 7.0.2. New fixture cases apply `Replace with Effect.zipWith` and expect
  `onExitFailureToOnError` with suppression actions only.
- **Validation only:** `lib/upstream.json` stays schema 5; stable 7.0.2 ships as `lib/tsc`, beta
  and next under `artifacts/typescript/<version>/`. Managed selection reads only the `typescript`
  component, so the resolver is unchanged. Since 0.68.0, 27 rules compute their rewrite only on a
  code-action request; the `fix-all` lane passes unchanged.
- **Validation only:** `internal/rules/new_schema_class.go` is unchanged, so the plugin's
  `newSchemaClass` guard stays. Its documented range is now 0.67.4 through 0.74.3.
- **Document:** `missingPipeableSignature` on exported `effect/ui` components. The rule (off by
  default) reports any exported value with a call signature of two or more fixed parameters and no
  data-last overload. A component is a callable `(h, options) => View.Child`. The 0.74.3
  command-line compiler reports the same TS377101 on the same line of a real workspace, so this is
  upstream rule behavior, not a plugin defect. The rule source is unchanged from 0.67.4 to upstream
  `main`.
- **Document:** Oxlint profiles 1.94.0–1.96.0 and Vite+ 1.6.0–1.8.0; Vite+ 1.7.0 and later lint
  with tsrs. No IDE-managed Oxlint configuration is added.

### Effect v4

- **Validation only:** the four files under `packages/effect/src/devtools` are unchanged, so the
  DevTools JSON wire shape is unchanged.
- **Validation only:** `Fiber.ts`, `Context.ts`, `Metric.ts`, `Tracer.ts`, `internal/core.ts`, and
  `internal/effect.ts` changed. The real-runtime instrumentation lane passes on 4.2.0, so the
  private current-fiber and Context keys still resolve and the instrumentation is unchanged.
- **Not applicable:** the new `effect/ui` modules. The plugin does not read them.

### Other references

- **IntelliJ template:** IntelliJ Platform Gradle Plugin 2.20.1 and a newer Gradle wrapper are
  already here (2.20.1, 9.9.3). `gradleVersion` is reconciled to 9.9.3. `archive: false` on the
  distribution upload is not adopted, because a later job downloads the artifact by name. The
  removed bundled-plugin test dependency was never used here.
- **VS Code extension, Zed extension, language service:** no upstream change.

### JetBrains builds

The compile target moves to WebStorm 2026.2.5.1 (`262.12573.63`), the newest stable build of the
262 line. The verifier and sandbox targets move to 2026.3.1 RC, the newest 263 builds at kickoff:
WebStorm `263.8311.103` and IntelliJ IDEA Ultimate `263.8311.100`. No 264 EAP was listed.

## Implemented change set

1. `EffectTsrsLocator` reads both tsrs version schemes and orders `tsrs10` after `tsrs9`, a
   prerelease before its release, and the old `0.x.y-ts…` versions before the new ones. Two new
   tests cover parsing, ordering, and picking the newest of several builds in one package.
2. Added eight directive-completion names and the 155-name `rule-names-0.74.3.json` snapshot.
3. Replaced the bundled schema with `tsgo-0.74.3.schema.json`.
4. Pinned LSP fixtures, the diagnostics CLI check, and CI to tsgo 0.74.3 / Effect 4.2.0, with the
   two new `new-diagnostics` cases.
5. Moved the runtime smoke fixture to Effect 4.2.0 and added 4.2.0 to the instrumentation matrix.
6. Modelled the 0.74.3 tsrs directory name in the managed-binary tests.
7. Set plugin version 0.1.14, the platform pins above, and `gradleVersion` 9.9.3.
8. Refreshed reference provenance, canary notes, smoke guidance, and this report. The parity matrix
   remains unchanged pending user-run WebStorm smoke.

## Verification evidence

### Published native binary and instrumentation

```bash
node scripts/verify-real-tsgo-lsp.mjs --binary <extracted @effect/tsgo-linux-x64@0.74.3>/lib/tsc
node scripts/verify-instrumentation.mjs --effect 4.2.0
```

All five LSP lanes (`healthy`, `failing`, `new-diagnostics`, `diagnostic-directives`, `fix-all`)
pass against each of these packaged executables with workspace `typescript@7.0.2` and
`effect@4.2.0`:

- `lib/tsc` (7.0.2), 27,050,144 bytes, SHA-256
  `5fd6ff74cd0d72e37795755564749cbac10c600d5750b9d168b0da52b74a2866`.
- `artifacts/typescript/7.1.0-beta/tsc`.
- `artifacts/tsrs/7.1.0-beta.tsrs7/tsrs`, 43,489,856 bytes, SHA-256
  `e478e2284bcb7910a514f146f519b749a89dc4c206869fe2aaaeef55030cb4d0`.

Before the fixtures were edited, the unchanged lanes also passed on `lib/tsc` with `effect@4.1.2`.
Initialize advertises inlay hints, semantic tokens, and pull diagnostics, with no execute-command
provider; Layer Mermaid stays on hover transport.

The instrumentation verifier passes on Effect `4.2.0`: span stack
`smoke.work > smoke.child > smoke.parent`, source and defect locations, interruption, and
legacy/cache controls. The other matrix versions were not rerun in this refresh. Native and Node
probes do not establish manual IDE parity.

### Release command

```bash
./gradlew clean check buildPlugin verifyPlugin --no-daemon --stacktrace
```

`BUILD SUCCESSFUL` on the final tree: 280 tests on the 262 compile target and 143 on the
WebStorm 263 compatibility job, 0 failures, 0 errors.

| Target | Verdict |
| --- | --- |
| `WS-262.12573.63` (compile target) | Compatible |
| `WS-263.8311.103` (WebStorm 2026.3.1 RC) | Compatible |
| `IU-263.8311.100` (IntelliJ IDEA Ultimate 2026.3.1 RC) | Compatible |

`qodanaScan` was not run locally: the checkout has a local `.idea`, which makes a local scan skip
the Gradle import and report nothing. The hosted Qodana job on the pull request is the evidence.

### Distribution

`build/distributions/effect-jetbrains-plugin-0.1.14.zip`, 5,561,412 bytes, SHA-256
`555c365e0cec2da09c9b91cc0d27202c845322128caea5137416c642b8a8684d`; `unzip -t` reports no errors.

Manual editor, DevTools, and paused-debugger smoke per `SMOKE_CHECKLIST.md` remains owed and is
distinct from automated proof.

## Deferred scope

- A rule-side exemption for `effect/ui` components in `missingPipeableSignature` belongs upstream
  in `Effect-TS/tsgo`. Until then, disable the rule per line, per file, or per package.
- Managed tsrs (Rust) engine selection for the Effect server, pending interactive qualification;
  `MANUAL` trials remain available.
- Oxlint execution stays with the official Oxc plugin.
- `docs/parity-matrix.md` remains untouched pending user WebStorm smoke.
- The `_effectGetLayerMermaid` execute-command bridge remains deferred; hover Mermaid is supported.
