# Upstream refresh — 2026-12-05

| Reference | Previous | Current | Commits | Plugin impact |
| --- | --- | --- | ---: | --- |
| Effect tsgo | a979877e | 5b64c147 | 14 | Added preferEffectNumber to completion, refreshed the published schema, exercised the data-first pipe conversion |
| Effect v4 | b16fde22 | 61f5f286 | 77 | No changes to the core DevTools, tracer or metrics implementation. Runtime fixtures stay on published 4.2.0 |
| VS Code extension | 64631d41 | 64631d41 | 0 | No instrumentation changes |
| Zed extension | 0c4f302c | 0c4f302c | 0 | No launcher changes |
| Language service | cb91d700 | cb91d700 | 0 | No schema comparison changes |
| IntelliJ template | a283cf8f | a283cf8f | 0 | No scaffolding changes |

The stable 0.76.0 LSP converts a nested Option.match, Array.filter and Array.map
to a pipe whose filter infers never. The new fixture exercises the published action,
pulls diagnostics and verifies restoration after one rejected edit. Giving the empty
array factory an explicit element type allows the same pipeline to type-check.

Gradle 9.9.3 and all five library coordinates already match their latest releases.
Qodana 2026.3.2 landed in #78. Kotlin 2.5.0, checkout v7, download-artifact v8
and the IDEA verifier target advance in this refresh.

The 0.76.0 real-server probes passed on the packaged stable, beta, RC and tsrs9
executables. The diagnostics CLI and LSP multisets agree across all five fixture
workspaces. The 4.2.0 instrumentation probe passed. The local 0.1.15 ZIP passed
archive integrity verification (5,559,260 bytes, SHA-256
`f9a7609169c2f0567ff9b5e468dd83457c6a5064dab3939d1e80192f20b4132e`).

Plugin Verifier reported Compatible for WS-262.12573.63, WS-263.8311.103 and
IU-263.8311.190. The Qodana Community JVM image also advances from 2026.1 to
2026.3. The native inference guard is tracked in Effect-TS/tsgo#1168.

The Kotlin 2.5.0 compiler targets language and standard library API 2.4 for the
262 IDE runtime. Four Qodana setter recommendations produce a read-only-property
compiler error on that SDK. The corresponding setter calls retain local inspection
exceptions. All other inspections retain the standard profile and zero threshold.
