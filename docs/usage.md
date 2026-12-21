# Usage Guide

## Plugin Surfaces

The current plugin experience is centered on three JetBrains-native surfaces:

- `Settings | Tools | Effect`
- the Effect LSP widget
- the `Effect Dev Tools` tool window

## Settings Page

The project-level Effect settings page is split into these sections:

| Section | Current purpose |
| --- | --- |
| `Binary` | Configure the default `MANUAL` path, or explicitly opt into managed `LATEST` / `PINNED` npm downloads |
| `Language Server` | Pass extra environment variables, initialization options JSON, common typed `@effect/tsgo` options, and advanced workspace configuration JSON |
| `Dev Tools` | Configure the runtime server port and metrics polling interval |
| `Debugger` | Configure instrumentation injection and show current debugger bridge status |

All user-visible Effect settings are project-scoped.

## LSP Features

The plugin is intended to expose the standard `@effect/tsgo` editor surface in supported
TypeScript and JavaScript files.

| Feature | Status | Notes |
| --- | --- | --- |
| Diagnostics | Implemented | Delivered through JetBrains LSP support |
| Code actions | Implemented | Uses standard LSP code-action flows; every Effect codemod quick fix is followed by a "Fix all '…' problems in file" entry in the Alt+Enter list (and in the fix's submenu) |
| Completion | Implemented | Uses standard LSP completion |
| Hover | Implemented | Uses standard LSP hover / quick documentation |
| Inlay hints | Implemented | Available on the `262.*`/`263.*` platform baseline |
| Document and workspace symbols | Implemented | Expected on the `262.*`/`263.*` platform baseline |
| Hover-based layer graph links | Implemented | This is the supported layer-graph path today |
| Local Mermaid graph action | Experimental | Editor/Tools action decodes a Layer hover link into local `.mmd` source; requires `noExternal=false` and `mermaidProvider="mermaid.live"`; rendered preview depends on IDE support |

The table above describes the shipped surface area. Recorded real-binary LSP smoke exists for the
fixtures below; full manual IDE/editor smoke and broader semantic coverage remain follow-up validation
items in this repo.

Effect diagnostic directive comments such as `// @effect-diagnostics-next-line strictEffectProvide:off`
and `/** @effect-diagnostics floatingEffect:skip-file */` are honored before LSP diagnostics become
JetBrains editor annotations. This keeps manual server configurations from showing stale red squiggles
for diagnostics that the source has explicitly disabled.

### Fix all problems of one rule in a file

Every codemod quick fix that `@effect/tsgo` offers on an Effect diagnostic (for example `Replace
yield* Effect.fail with yield*`, `Replace with Effect.map`, or `Add yield* statement`) is followed
directly in the Alt+Enter list by an entry named **Fix all '<fix title>' problems in file** (since
0.1.10; the same entry also stays in the fix's `…`/right-arrow submenu). `Disable <rule> …`
directive fixes get no such entry. Choosing it:

1. asks the running Effect language server for the file's current diagnostics
   (`textDocument/diagnostic`),
2. keeps the diagnostics of the same rule that no `@effect-diagnostics` directive silences and that
   the editor shows (see [`newSchemaClass` and classes that are not their own `Self`](#newschemaclass-and-classes-that-are-not-their-own-self)),
3. requests their quick fixes in one `textDocument/codeAction` call,
4. applies the fixes whose title matches the chosen one and whose edits do not overlap,
5. pulls the diagnostics again and undoes the pass if it introduced any new error, and
6. repeats until a pass changes nothing (at most 64 passes), so sites whose edits overlapped, and
   findings a rewrite exposes (a nested pipe chain that is only flat once its parent is fixed), are
   handled in the same run.

The whole run is one undoable change, and it can be cancelled from the progress dialog.

A fix at another site counts as "the same" when its title is identical, or differs only inside
quotes (`Remove redundant identifier 'x'` / `'y'`, `Convert to Effect.fn("a")` / `("b")`). Rules that
offer different rewrites per site (`Catch all errors with Effect.catch/catchAll` vs `Catch unexpected
errors with Effect.catchTag`) only apply the exact variant you picked, and a site where several fixes
share one title shape is skipped rather than guessed.

`@effect/tsgo` computes each site's fix independently, so fixes that are correct alone can conflict
once merged (two hoisted `const` declarations given the same generated name in one scope), and a few
upstream fixes are incorrect even alone. Error-severity diagnostics are compared, by code and
message, before and after each pass; errors that were already in the file do not count. When a merged
pass adds an error it is undone and the remaining sites are fixed one at a time, and a single fix that
still adds an error is left unapplied. The closing notification reports how many sites were fixed,
how many remain, and how many fixes were rejected this way. The `Disable <rule> for this line` / `for
entire file` directive fixes have no fix-all entry. `@effect/tsgo` itself only produces combined "fix
all" actions for providers that implement `GetAllCodeActions`, which the Effect fixables do not, so
this is a plugin-side feature.

### `newSchemaClass` and classes that are not their own `Self`

`newSchemaClass` (off by default, Effect v4 only) suggests `X.make(...)` in place of `new X(...)`.
`@effect/tsgo` 0.67.4 through 0.74.3 report it for every constructable Schema type that has a `make`
property, without checking that `make` returns what `new` returns. Effect types `make` as returning
`Self`, the type argument of `Schema.Class<Self>(...)`, so the two agree only when the class passes
itself there:

```ts
class Account extends Schema.Class<Account>("Account")({ id: Schema.String }) {}
new Account({ id: "a" })   // reported; Account.make({ id: "a" }) is an Account

// @alchemy.run/domain fills Self with a structural Instance<Tag, Fields> type.
class NotAMember extends Domain.Rejection("NotAMember") {}
new NotAMember()           // reported by the server, dropped by the plugin:
                           // NotAMember.make() is an Instance<"NotAMember", {}>, not a NotAMember

class Savings extends Account {}
new Savings({ id: "b" })   // dropped as well: Savings.make(...) is an Account
```

Since 0.1.12 the plugin does not show the diagnostic, or its `Replace with .make` fix, when the
constructed class is declared without itself as a type argument of the factory it extends. That covers
`Domain.Rejection`, `Domain.Event` and `Domain.Command` classes from `@alchemy.run/domain`, any other
factory that fills `Self` itself, and plain subclasses of a Schema class. "Fix all" skips the same
sites. The check reads the class declaration: the type arguments of the calls in its `extends` clause
(`Schema.Class<Self>(...)`, `Schema.TaggedErrorClass<Self>()(...)`, `Base.extend<Self>(...)`), or, for
`class A extends A_base` in a declaration file, the declared type of `A_base`. When the IDE cannot
resolve the import of the class (a `package.json` `exports` wildcard, or a package importing itself by
name), the class is looked up by name in the file the import specifier ends with.

The decision is also made while the project is indexing and before an edit is committed, because
WebStorm 2026.3 applies a file's diagnostics once, when the server sends them. If a class cannot be
read at that moment (its file changed while the IDE was closed and is not indexed yet), the diagnostic
is shown, `idea.log` says why (`newSchemaClass is shown for ...`), and the diagnostics are requested
again when indexing ends.

The diagnostic stays when the declaration cannot be read: for a class held in a
constant (`const X = Domain.Event("X")`), for a factory result handed to another call
(`class A extends wrap(Schema.Class<A>("A")({...}))`), for a default import of an unresolved module,
and when same-named classes disagree behind an import the IDE cannot resolve.

This is an editor filter. `effect-tsgo diagnostics` and the patched `tsc` still report these sites, so
a project that enables the rule and uses such classes needs `"newSchemaClass": "off"` in the tsconfig
that covers them, or `// @effect-diagnostics newSchemaClass:off` in the file, until the rule compares
the two types upstream. The `self-less-schema-class.ts` case of the real-binary `fix-all` lane records
the server behaviour this depends on.

### Current TSGO Smoke Targets

The current recorded real-binary smoke target is `@effect/tsgo@0.79.0` with
`typescript@7.1.2` (`gitHead` `715a8bf8d11b6ffac48be74167ea8caefa09e7a7`) and
`effect@4.2.1`. In addition to the existing
`catchToOrElseSucceed`, `redundantOrDie`, `schemaNumber`, `newSchemaClass`, `catchToIgnore`
(published as of 0.16.0), fixable `flatMapToMap` (as of 0.19.0), `missingPipeableSignature`
(0.21.0, off by default), `schemaOpaqueInstanceMember` (0.22.0, **error by default**, Effect v4
only), fixable `syncToSucceed` (0.23.0), and fixable `preferSchemaTypeProperty` (0.24.0, off by
default) coverage, the 0.25–0.27 line adds seven diagnostics: `schemaLiteralNonFinite` and
`floatingEffectInVitest` (both 0.25.0, **error by default**), and `abortControllerInEffect`,
`catchTagToCatchReason` (Effect v4 only), `catchChainToFirstSuccessOf`, the fixable
`preferUnsafeConstructor`, and `promiseInEffectSuccess` (warning by default) from 0.26.0.
`newSchemaClass` remains off by default. The 0.28–0.33 line adds one more: the fixable
`preferTypedSchemaDecoder` (0.33.0, suggestion by default, Effect v4 only), which offers a
`Replace with decodeSync`-style typed decoder rewrite; 0.31.0 also added an `Add yield* statement`
quick fix for `floatingEffect` findings inside yieldable `Effect.gen` contexts.

The 0.45.0 refresh adds published-binary coverage for `obsoleteSchemaImport` (Effect v4 warning,
suppression actions only), `preferSucceedSomeOrNone` and `allOfMapToForEach` (suggestions enabled at
warning in the fixture, with applied quick-fix edits), and `schemaSync` (off by default, enabled for
one line by a directive). The four rules deferred in the previous refresh—`allOfMapToForEach`,
`mapSomeToAsSome`, `catchDieToOrDie`, and `catchConditionalRefailToCatchIf`—are now published and
included in directive completion.

The 0.48.1 refresh adds published-binary coverage for the fixable `catchIfTagToCatchTag` and
`flatMapIgnoredParamToAndThen` (both 0.46.0, with applied `Replace with Effect.catchTag` /
`Replace with Effect.andThen` edits), the v4-only `catchRefailToTapError` suggestion (0.46.0, no
rewrite), and the v4-only `unstableApiUsage` / `experimentalApiUsage` warnings (0.47.0) for APIs
tagged `@stability unstable` or `@stability experimental`. Those two report the declaration as
`package/module#exportName`; since 0.48.0 the `allowedUnstableApis` and `allowedExperimentalApis`
plugin options accept either a whole module or that per-export form.

The 0.54.1 refresh adds published-binary coverage for the fixable `effectSleepZeroToYieldNow` and
`flatMapToTap` style suggestions (0.52.0, with applied `Replace with Effect.yieldNow` /
`Replace with Effect.tap` edits), the default-on `schemaClassMissingBrand` suggestion (0.52.0, v4
only), `errorPayloadShadowsName` suggestion (0.53.0), and `schemaClassObjectLiteral` warning
(0.54.0). The fixture enables `preferEffectArray` and `preferEffectRecord` (0.52.0, `effect-native`
preset) and `preferSchemaTaggedError` (0.52.0) through the tsconfig `diagnosticSeverity` option. It
enables `apiStabilityLeak` (0.50.0, v4 only, `maintainers` preset) with
`// @effect-diagnostics apiStabilityLeak:warning`. All four rules report warnings with suppression
actions only.
`preferNamespaceImport` and `preferBarrelImport` (0.53.0, off by default) report imports that
contradict `namespaceImportPackages` / `barrelImportPackages`, which may now also appear in per-file
`overrides`; they are in completion but not in the fixture.

The 0.67.4 refresh adds applied `Replace with Effect.as` (`mapConstToAs`) and
`Replace with Effect.flatten` (`flatMapIdentityToFlatten`) fixes. Completion covers all 147 published
rules, including now-published `preferEffectString`; the real-binary fixtures exercise a
representative subset.

Completion now offers 160 rule names. Version 0.79.0 added two default suggestions with rewrites:
`optionMatchToCombinator` replaces an `Option.match` that only unwraps the Option (or converts it to
an array) with `Option.getOrNull`, `Option.getOrUndefined`, `Option.getOrElse`, or `Option.toArray`,
and `optionMatchBooleanToPredicate` replaces an `Option.match` that folds to booleans with
`Option.isSome`, `Option.isNone`, or `Option.exists`. The 0.79.0 server also stops reporting
`missingPipeableSignature` on exported values whose call signature another file declares, such as
`effect/ui` components.

Version 0.78.0 brought completion to 158 rule names. The opt-in `noStaticLayerOnService` flags static layers on
service classes. The default suggestion `emptySchemaStructInTool` flags empty parameter structs in
AI tools and offers `Tool.EmptyParams` when a namespace qualifier is available.

Version 0.76.0 added the opt-in `preferEffectNumber` rule. The 0.74.3 refresh added eight rules, for 155 in completion. Three are suggestions by default:
`flatMapMapToZipWith` and `flatMapProvideServiceToProvideServiceEffect` (both with a quick fix) and
`onExitFailureToOnError` (no rewrite). Five are off by default: `forLoopPushToForEach`,
`missingConcurrencyOption`, `promiseAllInEffect`, `promiseRaceInEffect`, and
`sqlTaggedRowTypeToSqlSchema` (Effect v4). The fixture applies `Replace with Effect.zipWith` and
expects only the two suppression actions for `onExitFailureToOnError`.

Since 0.46.0 an unknown rule name in `diagnosticSeverity` reports `effect(unknownRuleName)` in
`tsconfig.json`, and a `strict` preset promotes every default-enabled diagnostic to an error. Both
are upstream configuration behavior; the plugin does not manage presets. New options include
`keyPatterns.target: "taggedClass"` and `brandedSchemaClasses`, which defaults to all five kinds
(`Class`, `TaggedClass`, `Error`, `TaggedError`, `Opaque`); `[]` disables branding, including
completion insertion. Both options support per-file overrides. Configuring deprecated
`preferSchemaOverJson` now reports the `deprecatedRuleName` configuration warning; use `globalJson` /
`globalJsonInEffect` instead.

npm `effect` `latest` is now the stable v4 line. Samples install the exact `effect@4.2.1` smoke
target so the verifier does not drift when the dist-tag advances. Effect 4.0 publishes former
`effect/unstable/*` modules at top-level paths, so a DevTools client imports from `effect/devtools`
(`effect/unstable/devtools` before rc.118).

Upstream rule metadata now marks `genericEffectServices` as v3-only and `schemaSyncInEffect` as
v3 + v4. `unsafeEffectTypeAssertion` moves from `effectNative` to `correctness`, including its
Oxlint preset placement. `schemaSync` defaults off in the language service, while the upstream
effect-native preset enables it at warning. These are upstream rule and preset choices; the plugin
consumes diagnostics and code actions through LSP. Oxlint and tsgolint remain upstream-managed
package contents, with no IDE-owned configuration or process lifecycle.

The upstream CLI also adds `diagnostics --list-files`, which reports each file's `file`,
`detectedEffect`, and `supportedEffect` values (and optional JSON `files`). The plugin's direct
`--lsp --stdio` launch is unchanged.

For common language-service options, prefer the typed settings controls. They emit `effect.*`
workspace configuration only when explicitly set, and they override duplicate raw JSON keys. Keep
`Workspace configuration JSON` for advanced options that do not yet have a dedicated control.

> **Where Effect options are read.** Current `@effect/tsgo` builds parse Effect language-service
> options (`inlays`, `mermaidProvider`, `noExternal`, `layerGraphFollowDepth`, `diagnosticSeverity`,
> …) from `tsconfig.json` &rarr; `compilerOptions.plugins` (the `@effect/language-service` entry) via
> `program.Options().Effect`. They are **not** read from LSP `initializationOptions` or
> `workspace/configuration`. The plugin still sends the typed values over LSP for forward
> compatibility, but to change server behavior today, set them in the workspace `tsconfig.json`.

### Effect option schema and warnings

For files named exactly `tsconfig.json` or `jsconfig.json`, the plugin supplies JSON-schema
completion and validation, including the `@effect/language-service` entry. Each config uses the
nearest ancestor directory containing `node_modules/@effect/tsgo/schema.json`; if none is found,
it uses the bundled **0.79.0** schema. An older installed workspace package can therefore change
which options completion and validation recognize. Explicit `$schema` declarations still follow
the IDE's normal schema-selection rules.

Settings validation checks Effect options in the raw initialization/workspace JSON fields, and
`Sync to tsconfig.json` checks the resulting Effect plugin entry. These schema findings are
advisory warnings: they do not block Apply or a sync write. Settings validation selects the schema
from the project directory's ancestors; sync selects it from the target config's directory.
Schema loading happens in the background. If a warning says the schema is loading, validate again
after loading finishes to see option warnings. A schema-load warning asks you to check the
workspace package installation.

### Sync typed options to tsconfig.json

1. Create a `tsconfig.json` in the IDE project root if one does not exist. Sync looks only for
   that file; it does not search nested packages, follow `extends`, or update other tsconfigs.
2. Set the typed language-server controls in `Settings | Tools | Effect`, then click
   `Sync to tsconfig.json`. This writes the currently visible form values, even before Apply,
   without applying the rest of the Settings page. Apply/OK separately saves the plugin settings;
   Apply alone does not write tsconfig options.
3. Alternatively, after applying settings, run
   `Tools | Effect: Sync Language-Service Options To tsconfig.json` to write the saved typed values.
4. Review the saved `compilerOptions.plugins` entry and restart the Effect LSP using the widget's
   `Restart` action.

Sync creates missing `compilerOptions`, `plugins`, and `@effect/language-service` structures and
adds or updates only explicitly configured typed keys. It merges individual `diagnosticSeverity`
entries and preserves other rules, manually managed Effect keys, other plugins, and JSONC comments.
Explicitly configured keys replace matching keys even if those were edited manually. Invalid JSON
or incompatible structures are reported without changing the file. Raw initialization/workspace
JSON is excluded from sync.

Sync is additive: clearing a control or choosing `Server default` does not delete a previously
written key. For example, sync `inlays=false`, then choose `Server default` and sync again:
`"inlays": false` remains in tsconfig. Removing a severity row likewise leaves its old override.
To restore the server default, manually remove the corresponding key from the
`@effect/language-service` entry (or its `diagnosticSeverity` object), save, and restart the Effect
LSP. With no typed options set, sync makes no changes.

A minimal tsconfig example for inlays and hover Mermaid links is:

```json
{
  "compilerOptions": {
    "plugins": [
      {
        "name": "@effect/language-service",
        "inlays": true,
        "mermaidProvider": "mermaid.live",
        "noExternal": false
      }
    ]
  }
}
```

The following is the equivalent LSP workspace configuration payload, not a tsconfig entry.
Current servers require the tsconfig options above:

```json
{
  "effect": {
    "inlays": true,
    "mermaidProvider": "mermaid.live",
    "noExternal": false,
    "layerGraphFollowDepth": 1,
    "diagnosticSeverity": {
      "catchToOrElseSucceed": "warning",
      "catchToIgnore": "warning",
      "flatMapToMap": "warning",
      "redundantOrDie": "warning",
      "schemaNumber": "warning",
      "newSchemaClass": "warning",
      "syncToSucceed": "warning",
      "schemaOpaqueInstanceMember": "error",
      "missingPipeableSignature": "off",
      "preferSchemaTypeProperty": "off",
      "preferUnsafeConstructor": "suggestion",
      "promiseInEffectSuccess": "warning",
      "floatingEffectInVitest": "error",
      "schemaLiteralNonFinite": "error"
    }
  }
}
```

### Recorded Real-Binary Smoke

On December 21, 2026, the real-binary verifier was run against the matching native Linux x64 npm binary
for `@effect/tsgo@0.79.0`; fixture workspaces install the validated `typescript@7.1.2` package
(`gitHead` `715a8bf8d11b6ffac48be74167ea8caefa09e7a7`, confirmed identical to the tarball's
`lib/upstream.json` `typescript.latest` component) and the explicit `effect@4.2.1` release.
All five lanes (`healthy`, `failing`, `new-diagnostics`, `diagnostic-directives`, `fix-all`) passed
against `lib/tsc` (7.1.2), `artifacts/typescript/7.0.2/tsc`, `artifacts/typescript/7.1.0-beta/tsc`,
`artifacts/typescript/7.1.1-rc/tsc`, and `artifacts/tsrs/7.1.0/tsrs`, with those same workspace dependencies. tsrs is the Rust
port (`oxc-project/tsrs`) of TypeScript 7.1, with Effect patches; it can be tried through `MANUAL`
mode and is not a managed selection. Interactive qualification remains follow-up work.

Command (since 0.52.0 the `latest` TypeScript build ships only as `lib/tsc`; other builds live
under `artifacts/typescript/<version>/`):

```bash
node scripts/verify-real-tsgo-lsp.mjs --binary /path/to/@effect/tsgo-linux-x64/lib/tsc
```

Observed through LSP:

- Healthy fixture: Layer hover includes Mermaid links, completion returned `44` items, document symbols
  included `Database`, `Cache`, and `appLayer`, workspace symbol search found `Database`, and inlay hints
  completed with no current hints.
- Failing fixture: `missingStarInYieldEffectGen` diagnostic appeared with quick fixes including
  `Replace yield with yield*`.
- New diagnostics fixture: `catchToOrElseSucceed`, `flatMapToMap`, `redundantOrDie`, `schemaNumber`,
  explicitly enabled `newSchemaClass`, `syncToSucceed`, `schemaOpaqueInstanceMember`,
  `preferUnsafeConstructor`, `promiseInEffectSuccess`, explicitly enabled `preferTypedSchemaDecoder`
  (0.33.0), and `floatingEffect` (inside a yieldable `Effect.gen` context) diagnostics appeared.
  Code actions included `Replace with Effect.orElseSucceed`, `Replace with Effect.map`,
  `Replace with Schema.Finite`, `Replace with Schema.FiniteFromString`,
  `Replace with Effect.succeed`, `Replace with Scope.makeUnsafe`, `Replace with decodeSync`
  (0.33.0), and `Add yield* statement` (the 0.31.0 floating-Effect quick fix).
- New published cases: `obsoleteSchemaImport` appeared once at warning severity with only the two
  suppression actions. `preferSucceedSomeOrNone` and `allOfMapToForEach` fixes produced
  `Effect.succeedSome(42)`, `Effect.succeedNone`, and `Effect.forEach`; applying the edits cleared
  those findings while preserving the fixture's one baseline error.
- 0.54.1 cases: `effectSleepZeroToYieldNow` and `flatMapToTap` fixes produced `Effect.yieldNow`
  and `Effect.tap((value) => audit(value))`; `schemaClassMissingBrand` reported the two unbranded v4
  classes, `schemaClassObjectLiteral` warned on the spread copy of a branded class instance, and
  `errorPayloadShadowsName` reported the `name` payload field. The opt-in `preferEffectArray`,
  `preferEffectRecord`, `preferSchemaTaggedError`, and `apiStabilityLeak` warnings appeared with only
  the two suppression actions each.
- 0.67.4 cases: `mapConstToAs` and `flatMapIdentityToFlatten` offered the applied
  `Replace with Effect.as` and `Replace with Effect.flatten` quick fixes.
- 0.74.3 cases: `flatMapMapToZipWith` offered the applied `Replace with Effect.zipWith` quick fix;
  `onExitFailureToOnError` appeared as a suggestion with only the two suppression actions.
- Diagnostic-directive fixture: next-line and section directives suppressed the intended
  `strictEffectProvide` and `floatingEffect` findings, then surfaced them again when re-enabled.
  The next-line `schemaSync:warning` directive enabled exactly one warning and did not affect the
  default-off examples before or after it.
- The published `0.79.0` compilers advertise inlay hints, semantic tokens, and pull diagnostics,
  with no `executeCommandProvider`. The local Mermaid action uses the encoded Layer hover link
  when no command bridge is advertised; manual IDE/editor validation remains follow-up work.

### Runtime Instrumentation Smoke

The companion `scripts/verify-instrumentation.mjs` probe copies the repository's
[`smoke-app`](../src/test/testData/fixtures/runtime/smoke-app/) fixture into temporary workspaces,
installs exact Effect `4.0.0-rc.112`, `4.0.0-rc.115`, `4.0.1`, `4.0.5`, `4.1.2`, `4.2.0`, and `4.2.1`, and injects
the same instrumentation used by the IDE:

```bash
node scripts/verify-instrumentation.mjs
```

All five versions passed span-stack, source/defect-location, and fiber-interruption assertions. Cache
and legacy-field controls exercise the rc.113+ transition and older runtime fallback. The fixture
also supplies a DevTools client, metrics, nested spans, a defect loop, an `Effect.never` long-runner,
and `example.ts` for the human editor pass. Follow its
[`SMOKE_CHECKLIST.md`](../src/test/testData/fixtures/runtime/smoke-app/SMOKE_CHECKLIST.md) for setup
and paused-session checks; automated Node results do not establish manual IDE parity.

### Open a local Layer Mermaid graph

Set `noExternal=false` and `mermaidProvider="mermaid.live"` in the tsconfig
`@effect/language-service` entry, then restart the Effect LSP. With the server running, place the
caret on a Layer declaration name and invoke `Effect Dev Tools: Show Layer Mermaid Graph` from the editor
context menu or Tools menu. The action decodes the hover's `mermaid.live` `pako:` link and opens
local `.mmd` source under `<IDE system path>/effect-tsgo/mermaid/`. A rendered preview depends on
the IDE's Mermaid support; opening source does not guarantee a preview. Copy source elsewhere to
keep it beyond cache cleanup.

If a server advertises `typescript.tsserverRequest` or `_effectGetLayerMermaid`, the action prefers
that execute-command transport. A custom server build is needed to test that unpublished bridge;
the hover fallback is available with the published server. Manual IDE/editor smoke remains pending.

## Editor Affordances

### Live templates

In a supported editor context, type a template abbreviation and use the IDE's live-template
expansion shortcut (check `Settings | Editor | Live Templates` for your configured key). Fill the template fields and body:

| Abbreviation | Expansion | Context / prerequisites |
| --- | --- | --- |
| `egen` | `Effect.gen(function*() { … })` | JavaScript or TypeScript; `Effect` in scope |
| `eservice` | Class extending `Effect.Service` | TypeScript; `Effect` in scope |
| `elayer` | `Layer.effect` with an `Effect.gen` body | JavaScript or TypeScript; `Layer`, `Effect`, and a service tag in scope |
| `eschema` | Class extending `Schema.Class` | TypeScript; `Schema` in scope |

Templates insert literal namespace references and do not add imports. Import the required
namespaces yourself. Check the generated APIs against your installed Effect version, especially
`Effect.Service`, which is a version-specific API; the templates do not adapt to every Effect release.

### Gutter markers

Open TypeScript or JavaScript source containing namespace references such as `Effect.gen`,
`Effect.fn`, `Effect.Service`, `Layer.effect`, or `Schema.Class`. Look for the gutter icon and hover
it to see the construct label. These are visual scanning aids with no navigation action. Matching
uses literal namespace/member text and PSI structure, not symbol resolution: renamed aliases may
be missed and unrelated objects with the same namespace text may receive markers.

## LSP Widget

The Effect LSP widget reports only language-server state.

### States

- `Not Configured`
- `Resolving Binary`
- `Checking For Update`
- `Downloading Binary`
- `Starting`
- `Running`
- `Restart Required`
- `Error`

### Actions

- `Restart`
- `Settings`
- `Logs`
- `Dev Tools`

Use the widget when you want to confirm startup state or trigger an LSP restart without reopening
settings.

## Effect Dev Tools

`Effect Dev Tools` is the home for runtime state and the current debugger guidance surface.

### Toolbar actions

- Start runtime server
- Stop runtime server
- Restart runtime server
- Select active client
- Open settings
- Reset metrics
- Reset tracer
- Attach the current debug session
- Refresh debug snapshots
- Toggle pause on defects
- Interrupt the current Effect fiber

### Tabs

| Tab | Status | What it shows today |
| --- | --- | --- |
| `Clients` | Implemented | Runtime server state, connected clients, selected-client details |
| `Metrics` | Implemented | Metrics for the active client, including metric details and tags |
| `Tracer` | Implemented | Span tree and span-event details for the active client |
| `Tracer Web` | Adapted | Browser-backed tracer view when JCEF is available |
| `Debug` | Adapted | Best-effort Context, Span Stack, Fibers, and Breakpoints snapshots from the active JetBrains debug session |

### Export a tracer snapshot

Connect an instrumented app, select its client in the Dev Tools toolbar, and capture spans in
`Tracer`. Run `Tools | Effect: Export Tracer Snapshot` to export that active client's captured span
tree as JSON. With no active client or captured root spans, the action shows a warning instead.
It writes `<IDE system path>/effect-tsgo/tracer/effect-tracer-<timestamp>.json` and opens the file
in the editor. Copy it to a project or another durable location before sharing or clearing caches;
the export destination is in the IDE system cache.

### Tracer history limits

Each runtime client retains at most **2,000 spans**, the newest **100 events per span**, and
pending events for at most **128 span IDs** whose spans have not arrived yet. When the span limit
is exceeded, the plugin evicts whole traces, preferring the oldest completed trace and falling
back to the oldest live trace. Excess per-span events are removed oldest first; pending event
IDs are also evicted oldest first.

The `Tracer` status shows dropped span and event counts when displaying retained spans. A JSON
export contains only the currently retained span tree and client metadata; it does not include
those dropped counts or recover evicted history. Export while the history you need is still
retained, and record the displayed dropped counts alongside a shared capture when relevant.

### Runtime model

- The runtime server listens locally inside the IDE.
- Metrics are requested from the selected client at the configured polling interval.
- Tracer updates come from streamed `Span` and `SpanEvent` protocol messages.
- Zero-client, empty, and runtime-error states are shown explicitly rather than hidden.

## Debug Tab

The `Debug` tab is the JetBrains-native adapted surface for VS Code's debug views:

- It can attach to the active JetBrains debug session.
- It can optionally inject bundled Effect instrumentation into Node.js run/debug configurations.
- It shows interactive `Context`, `Span Stack`, `Fibers`, and `Breakpoints` trees while the debug
  session is paused.
- It can copy selected debug values, reveal source locations when snapshot metadata includes a file,
  toggle span-stack ignore filtering, toggle pause-on-defects, and interrupt an interruptible fiber.

Runtime clients and paused debug-session inspection intentionally remain separate JetBrains surfaces.

## Deferred And Adapted Areas

| Area | Current state |
| --- | --- |
| Live debugger snapshots | Adapted; interactive trees are available while the attached session is paused and instrumentation is installed |
| Automatic Node.js run/debug instrumentation injection | Adapted; opt-in with a JetBrains run/debug allowlist and wildcard support |
| Optional advanced tracer / JCEF panel | Adapted |
| Local Mermaid graph action | Experimental IDE workflow; opens local `.mmd` source via Layer hover (`noExternal=false`, `mermaidProvider="mermaid.live"`); rendered preview requires suitable IDE support |
| Literal VS Code layout parity | Not a goal; JetBrains-native adapted UX is the current direction |

For the detailed parity inventory, see [VS Code and Zed parity matrix](parity-matrix.md).

Use [troubleshooting](troubleshooting.md) if startup or runtime behavior does not match the flow
above.
