`tsgo-0.74.3.schema.json` is the unmodified `package/schema.json` from
`npm pack @effect/tsgo@0.74.3` (base package, not a platform binary package).
SHA-256: `3f03d24754097af0fc712f1fa09ee8f2cc3c8d3cf27cafcbcd024dc23d4b2a81`.
Upstream: https://www.npmjs.com/package/@effect/tsgo/v/0.74.3 (MIT).

This is a complete draft-07 tsconfig schema, including the discriminated
`@effect/language-service` plugin entry. The separate `oxlint-schema.json` was
inspected but is for Oxlint configuration and is not used here.

WebStorm 262 and 263 already register an embedded TSConfig schema. The public
JSON Schema ProviderFactory extension supplies this complete schema with
`userSchema` precedence, preserving ordinary compiler-option completion without
a second embedded-schema conflict. Each tsconfig.json/jsconfig.json gets its
own provider; the schema file is resolved from its nearest ancestor's
node_modules/@effect/tsgo/schema.json on every request, falling back to this copy.
Explicit `$schema` declarations remain under the IDE's normal schema-selection rules.

Settings/sync validation is advisory and checks the Effect option fragment,
including local references, objects, arrays, alternatives, enums, types and
numeric bounds. It never fetches remote schema references. Schema bytes load on
a pooled thread; validation reports a loading warning if the cache is not ready.
