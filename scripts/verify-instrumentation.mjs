import assert from "node:assert/strict"
import { spawn } from "node:child_process"
import { cp, mkdtemp, readFile, writeFile } from "node:fs/promises"
import { tmpdir } from "node:os"
import path from "node:path"
import { fileURLToPath, pathToFileURL } from "node:url"
import { runInThisContext, runInNewContext } from "node:vm"

const scriptPath = fileURLToPath(import.meta.url)
const repoRoot = path.resolve(path.dirname(scriptPath), "..")
const fixtureRoot = path.join(repoRoot, "src/test/testData/fixtures/runtime/smoke-app")
const instrumentationPath = path.join(repoRoot, "src/main/resources/dev/effect/intellij/instrumentation/instrumentation.global.js")
const instrumentationKey = "effect/devtools/instrumentation"

function runCommand(command, args, cwd) {
  return new Promise((resolve, reject) => {
    const child = spawn(command, args, { cwd, stdio: ["ignore", "pipe", "pipe"], timeout: 120_000 })
    let output = ""
    child.stdout.on("data", (chunk) => { output += chunk.toString() })
    child.stderr.on("data", (chunk) => { output += chunk.toString() })
    child.on("error", reject)
    child.on("close", (code, signal) => {
      if (code === 0) resolve(output.trim())
      else reject(new Error(`${command} ${args.join(" ")} exited ${code} (${signal ?? "no signal"})\n${output}`))
    })
  })
}

function assertLocation(location) {
  assert.ok(location, "Expected a resolved source location")
  assert.ok(location.path?.endsWith("index.mjs"), `Expected fixture source, got ${JSON.stringify(location)}`)
  assert.ok(Number.isInteger(location.line) && location.line >= 0)
  assert.ok(Number.isInteger(location.column) && location.column >= 0)
}

// Structural controls exercise the existing v3 option/global path and old-v4 fields,
// including runtimes carrying both shapes. Runtime assertions below use real npm packages.
function verifyLegacyFallbacks(source) {
  const sandbox = {}
  runInNewContext(source, sandbox, { filename: instrumentationPath })
  const api = sandbox[instrumentationKey]
  const frame = { name: "legacy.child", stack: () => "at work (index.mjs:12:3)" }
  const parent = { _tag: "Span", name: "legacy.parent", spanId: "parent" }
  const child = { _tag: "Span", name: "legacy.child", spanId: "child", parent: { _tag: "Some", value: parent } }
  const observers = []
  const legacy = { id: () => ({ id: 3 }), currentSpan: child, currentStackFrame: frame, addObserver: (observer) => observers.push(observer) }
  sandbox["effect/FiberCurrent"] = legacy
  assert.equal(api.getCurrentFiber(), legacy)
  assert.deepEqual(Array.from(api.getFiberCurrentSpanStackSnapshot(legacy, 64), (span) => span.name), ["legacy.child", "legacy.parent"])
  assertLocation(api.getFiberCurrentSpanStackSnapshot(legacy, 64)[0])
  const modern = { ...legacy, cache: { span: { ...child, name: "cache.child" }, stackFrame: { ...frame, name: "cache.child", stack: () => "at work (index.mjs:24:5)" } } }
  const cached = api.getFiberCurrentSpanStackSnapshot(modern, 64)[0]
  assert.equal(cached.name, "cache.child", "Cache span must take precedence over legacy fields")
  assert.equal(cached.line, 23, "Cache frame must take precedence over legacy fields")
  api.togglePauseOnDefects()
  observers[0]({ _tag: "Failure", cause: { _tag: "Die", defect: "legacy defect" } })
  assertLocation(api.getBreakpointSnapshot().location)
}

function verifySnapshotControls(source) {
  const sandbox = {}
  runInNewContext(source, sandbox, { filename: instrumentationPath })
  const api = sandbox[instrumentationKey]
  let getterCalls = 0
  const service = { count: 42, nested: { ok: true } }
  for (const key of ["danger", "_tag", "constructor"]) {
    Object.defineProperty(service, key, { enumerable: true, get() {
      getterCalls++
      throw new Error("Getter executed")
    } })
  }
  const unreadable = new Proxy({}, { ownKeys() { throw new Error("Unavailable") } })
  const partial = new Proxy({ good: 1, bad: 2 }, {
    getOwnPropertyDescriptor(target, key) {
      if (key === "bad") throw new Error("Unavailable property")
      return Object.getOwnPropertyDescriptor(target, key)
    },
  })
  // A descriptor may fail on a later inspection even after Object.keys succeeded.
  let reads = 0
  const changing = new Proxy({ good: 1 }, {
    getOwnPropertyDescriptor(target, key) {
      if (key === "good" && ++reads > 1) throw new Error("Unavailable property")
      return Object.getOwnPropertyDescriptor(target, key)
    },
  })
  const fiber = { id: 1, context: { mapUnsafe: new Map([["Service", service], ["Proxy", unreadable], ["Partial", partial], ["Changing", changing]]) } }
  const values = api.getFiberCurrentContextSnapshot(fiber)
  assert.equal(getterCalls, 0)
  assert.equal(values.length, 4)
  const children = values[0].value.children
  assert.equal(children[0].label, "count")
  assert.equal(children[0].summary, "42")
  assert.equal(children[1].label, "nested")
  assert.equal(children[1].children[0].label, "ok")
  for (const child of children.slice(2)) assert.equal(child.summary, "[Accessor]")
  assert.equal(values[2].value.children[0].label, "good")
  assert.equal(values[2].value.children[1].label, "bad")
  assert.equal(values[2].value.children[1].summary, "[Unreadable]")
  assert.equal(values[3].value.children[0].summary, "[Unreadable]")
  assert.doesNotThrow(() => JSON.stringify(values))

  let toJSONCalls = 0
  const circular = { count: 1 }
  circular.self = circular
  const attributes = { bigint: 42n, circular, service, json: { toJSON() { toJSONCalls++; return "changed" } } }
  Object.defineProperty(attributes, "accessor", { enumerable: true, get() { getterCalls++; return 1 } })
  for (const storage of [new Map(Object.entries(Object.getOwnPropertyDescriptors(attributes)).filter(([, d]) => "value" in d).map(([key, d]) => [key, d.value])), attributes]) {
    fiber.cache = { span: { _tag: "Span", name: "safe", spanId: "safe", attributes: storage } }
    sandbox["~effect/Fiber/currentFiber"] = fiber
    const complete = {
      context: api.getFiberCurrentContextSnapshot(fiber),
      spanStack: api.getFiberCurrentSpanStackSnapshot(fiber, 64),
      fibers: api.getAliveFibersSnapshot(),
      breakpoints: api.getBreakpointSnapshot(),
    }
    assert.doesNotThrow(() => JSON.stringify(complete))
    assert.equal(getterCalls, 0)
    assert.equal(toJSONCalls, 0)
    for (const stack of [complete.spanStack, complete.fibers[0].stack]) {
      assert.equal(stack[0].name, "safe")
      assert.equal(stack[0].attributes[0][0], "bigint")
      assert.equal(stack[0].attributes[0][1].summary, "42")
      assert.equal(stack[0].attributes[1][1].children[1].summary, "[Circular]")
    }
  }
  // Remove this tracked fixture before the ID-count control below.
  const controlSandbox = {}
  runInNewContext(source, controlSandbox, { filename: instrumentationPath })
  const controlApi = controlSandbox[instrumentationKey]
  let idCalls = 0
  for (let id = 0; id < 1000; id++) {
    controlSandbox["effect/FiberCurrent"] = {
      id() { idCalls++; return { id } }, interruptible: true,
      cache: { span: { _tag: "Span", name: `fiber-${id}` } },
    }
  }
  idCalls = 0
  const fibers = controlApi.getAliveFibersSnapshot()
  assert.equal(fibers.length, 1000)
  assert.equal(idCalls, 1000, "Fiber IDs must be read once per fiber")
  assert.equal(fibers[999].id, "999")
  assert.equal(fibers[999].isCurrent, true)
  assert.ok(fibers.every((fiber, id) => fiber.stack[0].name === `fiber-${id}` && fiber.isInterruptible))
}

function verifyFiberRemoval(source) {
  for (const reverse of [false, true]) {
    const timings = []
    for (const count of [10_000, 40_000]) {
      const sandbox = {}
      runInNewContext(source, sandbox, { filename: instrumentationPath })
      const api = sandbox[instrumentationKey]
      const callbacks = []
      let interrupted = 0
      for (let id = 0; id < count; id++) {
        const observers = []
        sandbox["~effect/Fiber/currentFiber"] = { id, addObserver: (f) => observers.push(f), interruptUnsafe() { interrupted++ } }
        callbacks.push(() => observers.forEach((f) => f({ _tag: "Success" })))
      }
      if (reverse) callbacks.reverse()
      const start = performance.now()
      callbacks.slice(0, count - 1).forEach((f) => f())
      timings.push(performance.now() - start)
      const remaining = api.getAliveFibersSnapshot()
      assert.equal(remaining.length, 1)
      assert.equal(remaining[0].id, String(reverse ? 0 : count - 1))
      callbacks[0]() // A duplicate completion must preserve the live survivor.
      const afterDuplicate = api.getAliveFibersSnapshot()
      assert.equal(afterDuplicate.length, 1, "Duplicate completion removed a live survivor")
      assert.equal(afterDuplicate[0].id, remaining[0].id)
      api.interruptFiber(afterDuplicate[0].id)
      assert.equal(interrupted, 1)
      callbacks[count - 1]()
      assert.equal(api.getAliveFibersSnapshot().length, 0)
      callbacks[0]() // Duplicate completion must not remove another fiber.
      assert.equal(api.fibers.length, 0)
    }
    console.log(`Fiber completion ${reverse ? "reverse" : "FIFO"}: 10000=${timings[0].toFixed(2)}ms; 40000=${timings[1].toFixed(2)}ms`)
  }
}

async function verifyRuntime(workspace) {
  const source = await readFile(instrumentationPath, "utf8")
  // EffectDebugBridgeService evaluates this file, then uses this global API.
  runInThisContext(source, { filename: instrumentationPath })
  const api = globalThis[instrumentationKey]
  assert.ok(api)
  const { Effect, Fiber } = await import(pathToFileURL(path.join(workspace, "node_modules/effect/dist/index.js")))
  const { version } = JSON.parse(await readFile(path.join(workspace, "node_modules/effect/package.json"), "utf8"))
  const { nestedSpans, defectInNestedSpan, longRunner } = await import(pathToFileURL(path.join(workspace, "index.mjs")))
  let snapshot
  let legacyFieldsAbsent
  await Effect.runPromise(nestedSpans(Effect.sync(() => {
    const fiber = api.getCurrentFiber()
    assert.ok(fiber, "IDE current-fiber global must be populated while running")
    legacyFieldsAbsent = !("currentSpan" in fiber) && !("currentStackFrame" in fiber)
    if (version !== "4.0.0-rc.112") {
      assert.ok(legacyFieldsAbsent, `Negative control: ${version} must lack both legacy fields`)
      assert.ok(fiber.cache.span && fiber.cache.stackFrame)
    }
    snapshot = api.getFiberCurrentSpanStackSnapshot(fiber, 64)
    assert.deepEqual(snapshot.map((span) => span.name), ["smoke.work", "smoke.child", "smoke.parent"])
    assertLocation(snapshot.find((span) => span.path))
    assert.ok(api.getAliveFibersSnapshot().some((entry) => entry.isCurrent && entry.stack.length === 3))
    assert.ok(Array.isArray(api.getFiberCurrentContextSnapshot(fiber)))
  })))

  assert.equal(api.togglePauseOnDefects().pauseOnDefects, true)
  await Effect.runPromise(defectInNestedSpan())
  const pause = api.getBreakpointSnapshot()
  assert.equal(pause.pauseOnDefects, true)
  assert.equal(pause.values[0]?.label, "Fiber Defect")
  assertLocation(pause.location)
  assert.equal(api.getBreakpointSnapshot().location, null, "Pause state must be consumed")
  api.togglePauseOnDefects()

  const longFiber = Effect.runFork(longRunner)
  // Wait for the fork to suspend before requesting the same interrupt operation as the IDE.
  await new Promise((resolve) => setTimeout(resolve, 20))
  assert.ok(api.getAliveFibersSnapshot().some((fiber) => fiber.id === String(longFiber.id)))
  api.interruptFiber(String(longFiber.id))
  const exit = await Effect.runPromise(Fiber.await(longFiber))
  assert.equal(exit._tag, "Failure")
  assert.ok(exit.cause.reasons.some((reason) => reason._tag === "Interrupt"))
  assert.ok(!api.getAliveFibersSnapshot().some((fiber) => fiber.id === String(longFiber.id)))
  verifyLegacyFallbacks(source)
  verifySnapshotControls(source)
  verifyFiberRemoval(source)
  console.log(`spans=${snapshot.map((span) => span.name).join(" > ")}; source=${snapshot.find((span) => span.path).path}; defect=${pause.location.path}:${pause.location.line + 1}; legacyFieldsAbsent=${legacyFieldsAbsent}; interrupt=PASS; legacy/cache controls=PASS`)
}

async function main() {
  const args = process.argv.slice(2)
  if (args.length === 1 && args[0] === "--controls") {
    const source = await readFile(instrumentationPath, "utf8")
    verifyLegacyFallbacks(source)
    verifySnapshotControls(source)
    verifyFiberRemoval(source)
    console.log("Snapshot getter/proxy/labels and 1000-fiber linearity controls: PASS")
    return
  }
  if (args[0] === "--worker" && args.length === 2) {
    await verifyRuntime(args[1])
    return
  }
  assert.ok(args.length === 0 || (args.length === 2 && args[0] === "--effect"), "Usage: node scripts/verify-instrumentation.mjs [--effect 4.0.0-rc.112,4.0.5]")
  const versions = args.length ? args[1].split(",") : ["4.0.0-rc.112", "4.0.0-rc.115", "4.0.1", "4.0.5", "4.1.2", "4.2.0", "4.2.1"]
  assert.ok(versions.every((version) => /^\d+\.\d+\.\d+(?:-[\w.-]+)?$/.test(version)), "Use exact Effect versions")
  const results = []
  for (const version of versions) {
    const workspace = await mkdtemp(path.join(tmpdir(), "effect-instrumentation-"))
    try {
      await cp(fixtureRoot, workspace, { recursive: true, filter: (source) => !["node_modules", "dist", "package-lock.json"].includes(path.basename(source)) })
      const manifest = JSON.parse(await readFile(path.join(workspace, "package.json"), "utf8"))
      manifest.dependencies.effect = version
      await writeFile(path.join(workspace, "package.json"), `${JSON.stringify(manifest, null, 2)}\n`)
      await runCommand("npm", ["install", "--ignore-scripts", "--no-fund", "--no-audit", "--package-lock=false"], workspace)
      const installed = JSON.parse(await readFile(path.join(workspace, "node_modules/effect/package.json"), "utf8"))
      if (!("./devtools" in installed.exports)) {
        // Releases before rc.118 publish DevTools under the unstable path; the fixture uses the stable one.
        const entry = path.join(workspace, "index.mjs")
        await writeFile(entry, (await readFile(entry, "utf8")).replace('"effect/devtools"', '"effect/unstable/devtools"'))
      }
      const summary = await runCommand(process.execPath, [scriptPath, "--worker", workspace], workspace)
      results.push({ version, status: "PASS", summary, workspace })
    } catch (error) {
      results.push({ version, status: "FAIL", summary: error.stack || error.message, workspace })
    }
  }
  console.log("Effect version     Result  Evidence")
  for (const result of results) {
    console.log(`${result.version.padEnd(18)} ${result.status}    ${result.summary}\n  workspace: ${result.workspace}`)
  }
  if (results.some((result) => result.status === "FAIL")) process.exitCode = 1
}

main().catch((error) => {
  console.error(error.stack || error.message)
  process.exitCode = 1
})
