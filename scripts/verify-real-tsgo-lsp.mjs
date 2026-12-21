import { chmod, mkdtemp, readFile, writeFile, cp } from "node:fs/promises"
import { tmpdir } from "node:os"
import path from "node:path"
import { fileURLToPath, pathToFileURL } from "node:url"
import nodeAssert from "node:assert/strict"
import { spawn } from "node:child_process"

function fixtureRootForScript(scriptUrl) {
  const repoRoot = path.resolve(path.dirname(fileURLToPath(scriptUrl)), "..")
  return path.join(repoRoot, "src", "test", "testData", "fixtures", "lsp")
}

const fixturesRoot = fixtureRootForScript(import.meta.url)
const REQUEST_TIMEOUT_MS = 60_000

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms))
}

function parseArgs(argv) {
  const args = {}
  for (let index = 0; index < argv.length; index += 1) {
    const current = argv[index]
    if (current === "--self-test") {
      args.selfTest = true
    } else if (current === "--binary") {
      args.binary = argv[index + 1]
      index += 1
    } else if (current === "--only") {
      args.only = argv[index + 1]
      index += 1
    }
  }
  return args
}

const { binary, only = "all", selfTest = false } = parseArgs(process.argv.slice(2))
if (!binary && !selfTest) {
  console.error("Usage: node scripts/verify-real-tsgo-lsp.mjs --binary /path/to/tsgo [--only healthy|failing|new-diagnostics|diagnostic-directives|fix-all|all]")
  console.error("       node scripts/verify-real-tsgo-lsp.mjs --self-test")
  process.exit(1)
}

class LspClient {
  constructor(command, args, cwd) {
    this.nextId = 1
    this.pending = new Map()
    this.serverRequests = []
    this.notificationWaiters = []
    this.stdoutBuffer = Buffer.alloc(0)
    this.stderr = ""
    this.process = spawn(command, args, {
      cwd,
      stdio: ["pipe", "pipe", "pipe"],
    })
    this.process.stdout.on("data", (chunk) => this.handleStdout(chunk))
    this.process.stderr.on("data", (chunk) => {
      this.stderr += chunk.toString("utf8")
    })
    this.process.on("error", (error) => {
      for (const { reject, timeout } of this.pending.values()) {
        clearTimeout(timeout)
        reject(error)
      }
      this.pending.clear()
      for (const waiter of this.notificationWaiters.splice(0)) {
        waiter.reject(error)
      }
    })
    this.process.on("exit", (code, signal) => {
      const error = new Error(`LSP process exited early (code=${code}, signal=${signal})\n${this.stderr}`)
      for (const { reject, timeout } of this.pending.values()) {
        clearTimeout(timeout)
        reject(error)
      }
      this.pending.clear()
      for (const waiter of this.notificationWaiters.splice(0)) {
        waiter.reject(error)
      }
    })
  }

  send(message) {
    const payload = Buffer.from(JSON.stringify(message), "utf8")
    this.process.stdin.write(`Content-Length: ${payload.length}\r\n\r\n`)
    this.process.stdin.write(payload)
  }

  request(method, params, timeoutMs = REQUEST_TIMEOUT_MS) {
    const id = this.nextId++
    const promise = new Promise((resolve, reject) => {
      const timeout = setTimeout(() => {
        if (this.pending.delete(id)) {
          reject(new Error(`Timed out waiting for ${method}\n${this.stderr}`))
        }
      }, timeoutMs)
      this.pending.set(id, { resolve, reject, timeout })
    })
    this.send({
      jsonrpc: "2.0",
      id,
      method,
      params,
    })
    return promise
  }

  notify(method, params) {
    this.send({
      jsonrpc: "2.0",
      method,
      params,
    })
  }

  waitForNotification(method, predicate, timeoutMs = REQUEST_TIMEOUT_MS) {
    return new Promise((resolve, reject) => {
      const waiter = {
        method,
        predicate,
        resolve,
        reject,
        timeout: setTimeout(() => {
          this.notificationWaiters = this.notificationWaiters.filter((candidate) => candidate !== waiter)
          reject(new Error(`Timed out waiting for ${method}`))
        }, timeoutMs),
      }
      this.notificationWaiters.push(waiter)
    })
  }

  async shutdown() {
    try {
      await this.request("shutdown", null)
    } catch {
      // ignore shutdown races during cleanup
    }
    this.notify("exit", null)
    this.process.kill()
  }

  handleStdout(chunk) {
    this.stdoutBuffer = Buffer.concat([this.stdoutBuffer, chunk])
    while (true) {
      const headerEnd = this.stdoutBuffer.indexOf("\r\n\r\n")
      if (headerEnd === -1) {
        return
      }
      const header = this.stdoutBuffer.slice(0, headerEnd).toString("utf8")
      const contentLengthLine = header
        .split("\r\n")
        .find((line) => line.toLowerCase().startsWith("content-length:"))
      if (!contentLengthLine) {
        throw new Error(`Missing Content-Length header in:\n${header}`)
      }
      const contentLength = Number(contentLengthLine.split(":")[1].trim())
      const messageEnd = headerEnd + 4 + contentLength
      if (this.stdoutBuffer.length < messageEnd) {
        return
      }
      const body = this.stdoutBuffer.slice(headerEnd + 4, messageEnd).toString("utf8")
      this.stdoutBuffer = this.stdoutBuffer.slice(messageEnd)
      this.handleMessage(JSON.parse(body))
    }
  }

  handleMessage(message) {
    if (typeof message.id !== "undefined" && typeof message.method === "string") {
      this.handleServerRequest(message)
      return
    }

    if (typeof message.id !== "undefined") {
      const pending = this.pending.get(message.id)
      if (!pending) {
        return
      }
      this.pending.delete(message.id)
      clearTimeout(pending.timeout)
      if (Object.hasOwn(message, "error")) {
        pending.reject(new Error(JSON.stringify(message.error)))
      } else {
        pending.resolve(message.result)
      }
      return
    }

    for (const waiter of [...this.notificationWaiters]) {
      if (waiter.method !== message.method) {
        continue
      }
      if (!waiter.predicate(message.params)) {
        continue
      }
      clearTimeout(waiter.timeout)
      this.notificationWaiters = this.notificationWaiters.filter((candidate) => candidate !== waiter)
      waiter.resolve(message.params)
    }
  }

  handleServerRequest(message) {
    this.serverRequests.push(message.method)
    let result = null
    if (message.method === "workspace/configuration") {
      const items = Array.isArray(message.params?.items) ? message.params.items : []
      result = items.map(() => null)
    }
    this.send({
      jsonrpc: "2.0",
      id: message.id,
      result,
    })
  }
}

async function requestWithRetries(client, method, params, options = {}) {
  const {
    attempts = 3,
    timeoutMs = 20_000,
    delayMs = 5_000,
    responsePredicate = () => true,
  } = options

  let lastError
  for (let attempt = 1; attempt <= attempts; attempt += 1) {
    try {
      const result = await client.request(method, params, timeoutMs)
      if (responsePredicate(result)) {
        return result
      }
      lastError = new Error(`${method} returned an incomplete result on attempt ${attempt}`)
    } catch (error) {
      lastError = error
    }

    if (attempt < attempts) {
      console.error(`${method} attempt ${attempt} did not complete, retrying...`)
      await sleep(delayMs)
    }
  }

  throw lastError
}

async function copyFixtureWorkspace(name) {
  const source = path.join(fixturesRoot, name)
  const destination = await mkdtemp(path.join(tmpdir(), `effect-tsgo-${name}-`))
  await cp(source, destination, { recursive: true })
  return destination
}

async function runCommand(command, args, cwd) {
  await new Promise((resolve, reject) => {
    const child = spawn(command, args, {
      cwd,
      stdio: ["ignore", "pipe", "pipe"],
    })
    child.stdout.pipe(process.stderr)
    child.stderr.pipe(process.stderr)
    child.on("error", reject)
    child.on("exit", (code) => {
      if (code === 0) {
        resolve()
      } else {
        reject(new Error(`${command} ${args.join(" ")} failed with exit code ${code}`))
      }
    })
  })
}

function positionAt(text, needle, offset = 0) {
  const index = text.indexOf(needle)
  if (index === -1) {
    throw new Error(`Could not find "${needle}"`)
  }
  const absolute = index + offset
  const before = text.slice(0, absolute)
  const line = before.split("\n").length - 1
  const lastNewline = before.lastIndexOf("\n")
  const character = absolute - (lastNewline + 1)
  return { line, character }
}

function assert(condition, message) {
  if (!condition) {
    throw new Error(message)
  }
}

function hoverText(hover) {
  if (!hover || !hover.contents) {
    return ""
  }
  const { contents } = hover
  if (typeof contents === "string") {
    return contents
  }
  if (Array.isArray(contents)) {
    return contents.map((item) => hoverText({ contents: item })).join("\n")
  }
  if (typeof contents.value === "string") {
    return contents.value
  }
  return JSON.stringify(contents)
}

function fullDocumentRange(text) {
  const lines = text.split("\n")
  return {
    start: { line: 0, character: 0 },
    end: {
      line: lines.length - 1,
      character: lines[lines.length - 1].length,
    },
  }
}

function diagnosticMessages(diagnostics) {
  return diagnostics.map((diagnostic) => String(diagnostic.message ?? ""))
}

function diagnosticsForRule(diagnostics, ruleName) {
  return diagnostics.filter((diagnostic) => String(diagnostic.message ?? "").includes(`effect(${ruleName})`))
}

function hasDiagnosticOnLine(diagnostics, line) {
  return diagnostics.some((diagnostic) => diagnostic?.range?.start?.line === line)
}

function lineNumberOf(text, needle) {
  const index = text.indexOf(needle)
  assert(index >= 0, `Expected source to contain ${needle}`)
  return text.slice(0, index).split("\n").length - 1
}

function applyTextEdits(text, edits) {
  const offsetAt = (position) => {
    const lines = text.split("\n")
    return lines.slice(0, position.line).reduce((offset, line) => offset + line.length + 1, 0) + position.character
  }
  const ordered = edits.map((edit) => ({
    start: offsetAt(edit.range.start),
    end: offsetAt(edit.range.end),
    text: edit.newText,
  })).sort((a, b) => b.start - a.start)
  let previousStart = text.length
  for (const edit of ordered) {
    assert(edit.end <= previousStart, "Quick-fix edits must not overlap")
    text = text.slice(0, edit.start) + edit.text + text.slice(edit.end)
    previousStart = edit.start
  }
  return text
}

async function quickFixForDiagnostic(client, uri, diagnostic, title) {
  assert(diagnostic, `Missing diagnostic for ${title}`)
  const actions = await client.request("textDocument/codeAction", {
    textDocument: { uri },
    range: diagnostic.range,
    context: { diagnostics: [diagnostic], only: ["quickfix"] },
  })
  const action = actions?.find((candidate) => candidate.title === title)
  assert(action, `Expected quick fix ${title}; received ${JSON.stringify(actions)}`)
  const edits = action.edit?.changes?.[uri] ?? action.edit?.documentChanges
    ?.filter((change) => change.textDocument?.uri === uri).flatMap((change) => change.edits) ?? []
  assert(edits.length > 0, `Expected actual text edits for ${title}`)
  return edits
}

function diagnosticsFromReport(report) {
  if (Array.isArray(report)) {
    return report
  }
  if (Array.isArray(report?.items)) {
    return report.items
  }
  if (report?.relatedDocuments && typeof report.relatedDocuments === "object") {
    return Object.values(report.relatedDocuments).flatMap(diagnosticsFromReport)
  }
  return []
}

async function pullDiagnosticsWithRetries(client, uri, predicate) {
  const report = await requestWithRetries(client, "textDocument/diagnostic", {
    textDocument: { uri },
  }, {
    attempts: 6,
    timeoutMs: 15_000,
    delayMs: 2_500,
    responsePredicate: (candidate) => {
      const diagnostics = diagnosticsFromReport(candidate)
      return Array.isArray(diagnostics) && diagnostics.length > 0 && predicate(diagnostics)
    },
  })
  return diagnosticsFromReport(report)
}

async function verifyHealthyWorkspace(workspacePath) {
  const indexPath = path.join(workspacePath, "src", "index.ts")
  const indexText = await readFile(indexPath, "utf8")
  const indexUri = pathToFileURL(indexPath).href
  const completionPath = path.join(workspacePath, "src", "completion-probe.ts")
  const completionUri = pathToFileURL(completionPath).href
  const completionText = `import { Layer } from "effect"

Layer.`
  const workspaceUri = pathToFileURL(workspacePath).href
  await writeFile(completionPath, completionText)

  const client = new LspClient(binary, ["--lsp", "--stdio"], workspacePath)
  try {
    const initializeResult = await client.request("initialize", {
      processId: process.pid,
      clientInfo: { name: "effect-jetbrains-plugin-lsp-verifier", version: "1" },
      rootPath: workspacePath,
      rootUri: workspaceUri,
      workspaceFolders: [
        {
          uri: workspaceUri,
          name: path.basename(workspacePath),
        },
      ],
      capabilities: {
        textDocument: {
          hover: { contentFormat: ["markdown", "plaintext"] },
          completion: { completionItem: { snippetSupport: true } },
          codeAction: {
            codeActionLiteralSupport: {
              codeActionKind: {
                valueSet: ["quickfix", "refactor", "source"],
              },
            },
          },
          documentSymbol: { hierarchicalDocumentSymbolSupport: true },
          inlayHint: { dynamicRegistration: false },
        },
        workspace: {
          symbol: {},
        },
      },
    })
    console.error("healthy capabilities:", JSON.stringify(initializeResult.capabilities ?? {}, null, 2))
    client.notify("initialized", {})
    client.notify("workspace/didChangeConfiguration", { settings: {} })
    client.notify("textDocument/didOpen", {
      textDocument: {
        uri: indexUri,
        languageId: "typescript",
        version: 1,
        text: indexText,
      },
    })
    client.notify("textDocument/didOpen", {
      textDocument: {
        uri: completionUri,
        languageId: "typescript",
        version: 1,
        text: completionText,
      },
    })
    await client
      .waitForNotification("textDocument/publishDiagnostics", (params) => params.uri === indexUri, 5_000)
      .catch(() => {})

    const documentSymbols = await requestWithRetries(client, "textDocument/documentSymbol", {
      textDocument: { uri: indexUri },
    }, {
      attempts: 4,
      timeoutMs: 20_000,
      responsePredicate: (symbols) => Array.isArray(symbols) && symbols.length > 0,
    })
    const documentSymbolNames = documentSymbols.map((symbol) => symbol.name)
    assert(documentSymbolNames.includes("appLayer"), "Expected document symbols to include appLayer")
    assert(documentSymbolNames.includes("Database"), "Expected document symbols to include Database")

    const hover = await requestWithRetries(client, "textDocument/hover", {
      textDocument: { uri: indexUri },
      position: positionAt(indexText, "appLayer"),
    }, {
      attempts: 4,
      timeoutMs: 25_000,
      delayMs: 7_500,
      responsePredicate: (result) => hoverText(result).length > 0,
    })
    const hoverBody = hoverText(hover)
    assert(hoverBody.includes("Layer.Layer<Cache"), "Expected Layer hover content for appLayer")
    assert(hoverBody.includes("Show full graph"), "Expected Mermaid graph link in Layer hover")

    const completion = await requestWithRetries(client, "textDocument/completion", {
      textDocument: { uri: completionUri },
      position: positionAt(completionText, "Layer.", "Layer.".length),
    }, {
      attempts: 4,
      timeoutMs: 20_000,
      responsePredicate: (result) => {
        const items = Array.isArray(result) ? result : result?.items
        return Array.isArray(items) && items.length > 0
      },
    })
    const completionItems = Array.isArray(completion) ? completion : completion.items
    assert(completionItems.length > 0, "Expected completion items for Layer.")
    assert(completionItems.some((item) => String(item.label).includes("provide")), "Expected Effect completion for Layer.")

    // The pinned compiler returns no hints for this fixture (docs/usage.md). This probes
    // capability/response compatibility only; it does not prove rendered Effect hints.
    assert(initializeResult.capabilities?.inlayHintProvider, "Expected advertised inlay hint capability")
    const inlayHints = await requestWithRetries(client, "textDocument/inlayHint", {
      textDocument: { uri: indexUri },
      range: {
        start: { line: 0, character: 0 },
        end: (() => {
          const lines = indexText.split("\n")
          return {
            line: lines.length - 1,
            character: lines[lines.length - 1].length,
          }
        })(),
      },
    }, {
      attempts: 4,
      timeoutMs: 20_000,
      responsePredicate: (hints) => hints === null || Array.isArray(hints),
    })
    const normalizedInlayHints = Array.isArray(inlayHints) ? inlayHints : []

    const workspaceSymbols = await requestWithRetries(client, "workspace/symbol", {
      query: "Database",
    }, {
      attempts: 4,
      timeoutMs: 20_000,
      responsePredicate: (symbols) => Array.isArray(symbols) && symbols.some((symbol) => symbol.name === "Database"),
    })
    assert(Array.isArray(workspaceSymbols) && workspaceSymbols.some((symbol) => symbol.name === "Database"), "Expected workspace symbols to include Database")

    return {
      hoverHasMermaidLink: true,
      executeCommands: initializeResult.capabilities?.executeCommandProvider?.commands ?? [],
      completionItems: completionItems.length,
      inlayHints: normalizedInlayHints.length,
      inlayHintEvidence: {
        scope: "capability-only",
        advertised: true,
        response: inlayHints === null ? "null" : "array",
        positiveHintRenderingVerified: false,
      },
      documentSymbols: documentSymbolNames,
      workspaceSymbolCount: workspaceSymbols.length,
      workspacePath,
    }
  } finally {
    await client.shutdown()
  }
}

async function verifyNewDiagnosticsWorkspace(workspacePath) {
  const filePath = path.join(workspacePath, "src", "index.ts")
  const text = await readFile(filePath, "utf8")
  const uri = pathToFileURL(filePath).href
  const workspaceUri = pathToFileURL(workspacePath).href
  const client = new LspClient(binary, ["--lsp", "--stdio"], workspacePath)
  try {
    const initializeResult = await client.request("initialize", {
      processId: process.pid,
      clientInfo: { name: "effect-jetbrains-plugin-lsp-verifier", version: "1" },
      rootPath: workspacePath,
      rootUri: workspaceUri,
      workspaceFolders: [
        {
          uri: workspaceUri,
          name: path.basename(workspacePath),
        },
      ],
      capabilities: {
        textDocument: {
          codeAction: {
            codeActionLiteralSupport: {
              codeActionKind: {
                valueSet: ["quickfix", "refactor", "source"],
              },
            },
          },
        },
      },
      workspace: {},
    })
    console.error("new diagnostics capabilities:", JSON.stringify(initializeResult.capabilities ?? {}, null, 2))
    client.notify("initialized", {})
    client.notify("workspace/didChangeConfiguration", { settings: {} })
    client.notify("textDocument/didOpen", {
      textDocument: {
        uri,
        languageId: "typescript",
        version: 1,
        text,
      },
    })

    const diagnostics = await pullDiagnosticsWithRetries(
      client,
      uri,
      (candidateDiagnostics) => {
        const messages = diagnosticMessages(candidateDiagnostics)
        return messages.some((message) => message.includes("effect(catchToOrElseSucceed)")) &&
          messages.some((message) => message.includes("effect(flatMapToMap)")) &&
          messages.some((message) => message.includes("effect(redundantOrDie)")) &&
          messages.some((message) => message.includes("effect(schemaNumber)")) &&
          messages.some((message) => message.includes("effect(newSchemaClass)")) &&
          messages.some((message) => message.includes("effect(syncToSucceed)")) &&
          messages.some((message) => message.includes("effect(schemaOpaqueInstanceMember)")) &&
          messages.some((message) => message.includes("effect(preferTypedSchemaDecoder)")) &&
          messages.some((message) => message.includes("effect(preferUnsafeConstructor)")) &&
          messages.some((message) => message.includes("effect(promiseInEffectSuccess)")) &&
          messages.some((message) => message.includes("effect(obsoleteSchemaImport)")) &&
          messages.some((message) => message.includes("effect(preferSucceedSomeOrNone)")) &&
          messages.some((message) => message.includes("effect(allOfMapToForEach)")) &&
          messages.some((message) => message.includes("effect(floatingEffect)")) &&
          messages.some((message) => message.includes("effect(effectSleepZeroToYieldNow)")) &&
          messages.some((message) => message.includes("effect(flatMapToTap)")) &&
          messages.some((message) => message.includes("effect(schemaClassObjectLiteral)")) &&
          messages.some((message) => message.includes("effect(apiStabilityLeak)"))
      },
    )
    const messages = diagnosticMessages(diagnostics)
    assert(
      messages.some((message) => message.includes("effect(flatMapToMap)")),
      "Expected flatMapToMap diagnostic (published since @effect/tsgo 0.19.0)",
    )
    assert(
      messages.some((message) => message.includes("effect(newSchemaClass)")),
      "Expected newSchemaClass diagnostic (v4-only, enabled via tsconfig diagnosticSeverity)",
    )
    assert(
      messages.some((message) => message.includes("effect(syncToSucceed)")),
      "Expected syncToSucceed diagnostic (published since @effect/tsgo 0.23.0)",
    )
    assert(
      messages.some((message) => message.includes("effect(schemaOpaqueInstanceMember)")),
      "Expected schemaOpaqueInstanceMember diagnostic (v4-only, published since @effect/tsgo 0.22.0)",
    )
    assert(
      messages.some((message) => message.includes("effect(preferUnsafeConstructor)")),
      "Expected preferUnsafeConstructor diagnostic (published since @effect/tsgo 0.26.0)",
    )
    assert(
      messages.some((message) => message.includes("effect(promiseInEffectSuccess)")),
      "Expected promiseInEffectSuccess diagnostic (published since @effect/tsgo 0.26.0)",
    )
    assert(
      messages.some((message) => message.includes("effect(preferTypedSchemaDecoder)")),
      "Expected preferTypedSchemaDecoder diagnostic (published since @effect/tsgo 0.33.0)",
    )
    assert(
      messages.some((message) => message.includes("effect(floatingEffect)")),
      "Expected floatingEffect diagnostic inside the yieldable Effect.gen context",
    )

    const codeActions = await client.request("textDocument/codeAction", {
      textDocument: { uri },
      range: fullDocumentRange(text),
      context: {
        diagnostics,
      },
    })
    const codeActionTitles = Array.isArray(codeActions)
      ? codeActions.map((action) => String(action.title ?? ""))
      : []

    assert(
      codeActionTitles.some((title) => title.includes("Effect.orElseSucceed")),
      "Expected catchToOrElseSucceed code action to mention Effect.orElseSucceed",
    )
    assert(
      codeActionTitles.some((title) => title.includes("Effect.map")),
      "Expected flatMapToMap code action to mention Effect.map",
    )
    assert(
      codeActionTitles.some((title) => title.includes("Schema.Finite")),
      "Expected schemaNumber code action to mention Schema.Finite",
    )
    assert(
      codeActionTitles.some((title) => title.includes("Schema.FiniteFromString")),
      "Expected schemaNumber code action to mention Schema.FiniteFromString",
    )
    assert(
      codeActionTitles.some((title) => title.includes("Effect.succeed") && !title.includes("orElseSucceed")),
      "Expected syncToSucceed code action to mention Effect.succeed",
    )
    assert(
      codeActionTitles.some((title) => title.includes("Scope.makeUnsafe")),
      "Expected preferUnsafeConstructor code action to mention Scope.makeUnsafe",
    )
    assert(
      codeActionTitles.some((title) => title.includes("Replace with decodeSync")),
      "Expected preferTypedSchemaDecoder code action to offer the typed decodeSync replacement (published since @effect/tsgo 0.33.0)",
    )
    assert(
      codeActionTitles.some((title) => title.includes("Add yield* statement")),
      "Expected floatingEffect code action to offer the yield* quick fix in yieldable contexts (published since @effect/tsgo 0.31.0)",
    )

    for (const title of ["Replace with Effect.catchTag", "Replace with Effect.andThen"]) {
      assert(codeActionTitles.includes(title), `Expected the "${title}" quick fix (published since @effect/tsgo 0.46.0)`)
    }
    assert(
      diagnosticsForRule(diagnostics, "catchRefailToTapError").length === 1 &&
        !codeActionTitles.some((title) => title.includes("Effect.tapError")),
      "Expected one catchRefailToTapError suggestion without a rewrite (published since @effect/tsgo 0.46.0)",
    )
    for (const [rule, name] of [["unstableApiUsage", "unstablePreviewApi"], ["experimentalApiUsage", "experimentalPreviewApi"]]) {
      // The apiStabilityLeak case below adds a second experimental export, so match by name.
      const stability = diagnosticsForRule(diagnostics, rule).filter((diagnostic) => diagnostic.message.includes(`#${name}\``))
      assert(
        stability.length === 1 && stability[0].severity === 2,
        `Expected one ${rule} warning naming the export as module#${name} (published since @effect/tsgo 0.47.0): ${JSON.stringify(stability)}`,
      )
    }

    // Published between 0.49.0 and 0.54.1: default-on correctness rules.
    const missingBrand = diagnosticsForRule(diagnostics, "schemaClassMissingBrand")
    assert(
      missingBrand.length === 2 && missingBrand.every((diagnostic) => diagnostic.severity === 4),
      `Expected v4 schemaClassMissingBrand suggestions on the unbranded Point and Label classes (published since @effect/tsgo 0.52.0): ${JSON.stringify(missingBrand)}`,
    )
    const objectLiteral = diagnosticsForRule(diagnostics, "schemaClassObjectLiteral")
    assert(
      objectLiteral.length === 1 && objectLiteral[0].severity === 2 && objectLiteral[0].message.includes("'BrandedPoint'") &&
        objectLiteral[0].range.start.line === lineNumberOf(text, "export const copiedPoint"),
      `Expected one schemaClassObjectLiteral warning on the spread copy (published since @effect/tsgo 0.54.0): ${JSON.stringify(objectLiteral)}`,
    )
    const shadowedName = diagnosticsForRule(diagnostics, "errorPayloadShadowsName")
    assert(
      shadowedName.length === 1 && shadowedName[0].severity === 4 &&
        shadowedName[0].range.start.line === lineNumberOf(text, "class ToolNotFound") &&
        shadowedName[0].range.start.character === "class ToolNotFound extends ".length,
      `Expected errorPayloadShadowsName on the ToolNotFound extends clause for a separately declared payload: ${JSON.stringify(shadowedName)}`,
    )
    // Opt-in rules with suppression actions only.
    for (const [rule, count, fragment] of [
      ["preferEffectArray", 2, "effect/Array.findFirst"],
      ["preferEffectRecord", 1, "effect/Record.toEntries"],
      ["preferSchemaTaggedError", 3, "Schema.TaggedError"],
      ["apiStabilityLeak", 1, "#StableShape` exposes `ExperimentalShape`"],
      ["noStaticLayerOnService", 1, "service class 'Greeter'"],
    ]) {
      const found = diagnosticsForRule(diagnostics, rule)
      assert(
        found.length === count && found.every((diagnostic) => diagnostic.severity === 2) &&
          found.some((diagnostic) => diagnostic.message.includes(fragment)),
        `Expected ${count} opt-in ${rule} warning(s) mentioning ${fragment}: ${JSON.stringify(found)}`,
      )
      const actions = await client.request("textDocument/codeAction", {
        textDocument: { uri },
        range: found[0].range,
        context: { diagnostics: [found[0]], only: ["quickfix"] },
      })
      assert(
        actions.length === 2 && actions.every((action) => action.title.startsWith(`Disable ${rule} for `)),
        `Expected only suppression actions for ${rule}: ${JSON.stringify(actions)}`,
      )
    }
    assert(hasDiagnosticOnLine(diagnosticsForRule(diagnostics, "noStaticLayerOnService"), lineNumberOf(text, "static Test")),
      "Expected noStaticLayerOnService on the static layer")
    for (const [rule, read] of [["processEnv", "const envRead ="], ["processEnvInEffect", "return process.env.APP_MODE"]]) {
      const found = diagnosticsForRule(diagnostics, rule)
      assert(found.length === 1 && found[0].severity === 2 && hasDiagnosticOnLine(found, lineNumberOf(text, read)),
        `Expected ${rule} only on the environment read: ${JSON.stringify(found)}`)
    }

    const obsolete = diagnosticsForRule(diagnostics, "obsoleteSchemaImport")
    assert(obsolete.length === 1 && obsolete[0].severity === 2, "Expected one v4 obsoleteSchemaImport warning")
    const obsoleteActions = await client.request("textDocument/codeAction", {
      textDocument: { uri },
      range: obsolete[0].range,
      context: { diagnostics: obsolete, only: ["quickfix"] },
    })
    assert(obsoleteActions.length === 2 && obsoleteActions.every((action) => action.title.startsWith("Disable obsoleteSchemaImport for ")),
      `Expected only suppression actions, no obsoleteSchemaImport migration fix: ${JSON.stringify(obsoleteActions)}`)

    const optionDiagnostics = diagnosticsForRule(diagnostics, "preferSucceedSomeOrNone")
    assert(optionDiagnostics.length === 2, "Expected both Some and None diagnostics")
    const someEdits = await quickFixForDiagnostic(client, uri,
      optionDiagnostics.find((diagnostic) => diagnostic.range.start.line === lineNumberOf(text, "export const some")),
      "Replace with Effect.succeedSome")
    const noneEdits = await quickFixForDiagnostic(client, uri,
      optionDiagnostics.find((diagnostic) => diagnostic.range.start.line === lineNumberOf(text, "export const none")),
      "Replace with Effect.succeedNone")
    const mappingEdits = await quickFixForDiagnostic(client, uri,
      diagnosticsForRule(diagnostics, "allOfMapToForEach")[0], "Replace with Effect.forEach")
    const catchTagEdits = await quickFixForDiagnostic(client, uri,
      diagnosticsForRule(diagnostics, "catchIfTagToCatchTag")[0], "Replace with Effect.catchTag")
    const andThenEdits = await quickFixForDiagnostic(client, uri,
      diagnosticsForRule(diagnostics, "flatMapIgnoredParamToAndThen")[0], "Replace with Effect.andThen")
    const yieldNowEdits = await quickFixForDiagnostic(client, uri,
      diagnosticsForRule(diagnostics, "effectSleepZeroToYieldNow")[0], "Replace with Effect.yieldNow")
    const tapEdits = await quickFixForDiagnostic(client, uri,
      diagnosticsForRule(diagnostics, "flatMapToTap")[0], "Replace with Effect.tap")
    // Published between 0.55.0 and 0.67.4: default-on suggestions with rewrites.
    for (const rule of ["mapConstToAs", "flatMapIdentityToFlatten"]) {
      const found = diagnosticsForRule(diagnostics, rule)
      assert(found.length === 1 && found[0].severity === 4,
        `Expected one ${rule} suggestion (published since @effect/tsgo 0.55.0–0.67.4): ${JSON.stringify(found)}`)
    }
    const asEdits = await quickFixForDiagnostic(client, uri,
      diagnosticsForRule(diagnostics, "mapConstToAs")[0], "Replace with Effect.as")
    const flattenEdits = await quickFixForDiagnostic(client, uri,
      diagnosticsForRule(diagnostics, "flatMapIdentityToFlatten")[0], "Replace with Effect.flatten")
    // Published between 0.68.0 and 0.74.3: default-on suggestions, one with a rewrite and one without.
    for (const rule of ["flatMapMapToZipWith", "onExitFailureToOnError"]) {
      const found = diagnosticsForRule(diagnostics, rule)
      assert(found.length === 1 && found[0].severity === 4,
        `Expected one ${rule} suggestion (published since @effect/tsgo 0.68.0–0.74.3): ${JSON.stringify(found)}`)
    }
    assert(hasDiagnosticOnLine(diagnosticsForRule(diagnostics, "flatMapMapToZipWith"), lineNumberOf(text, "export const zippedResult")),
      "Expected flatMapMapToZipWith to report only the constant inner effect")
    const zipWithEdits = await quickFixForDiagnostic(client, uri,
      diagnosticsForRule(diagnostics, "flatMapMapToZipWith")[0], "Replace with Effect.zipWith")
    const onErrorActions = await client.request("textDocument/codeAction", {
      textDocument: { uri },
      range: diagnosticsForRule(diagnostics, "onExitFailureToOnError")[0].range,
      context: { diagnostics: diagnosticsForRule(diagnostics, "onExitFailureToOnError"), only: ["quickfix"] },
    })
    assert(
      onErrorActions.length === 2 && onErrorActions.every((action) => action.title.startsWith("Disable onExitFailureToOnError for ")),
      `Expected only suppression actions for onExitFailureToOnError: ${JSON.stringify(onErrorActions)}`,
    )
    // Published in 0.79.0: default-on Option.match suggestions with rewrites.
    for (const [rule, line] of [["optionMatchToCombinator", "export const nicknameOrNull"], ["optionMatchBooleanToPredicate", "export const hasNickname"]]) {
      const found = diagnosticsForRule(diagnostics, rule)
      assert(found.length === 1 && found[0].severity === 4 && hasDiagnosticOnLine(found, lineNumberOf(text, line)),
        `Expected one ${rule} suggestion (published since @effect/tsgo 0.79.0): ${JSON.stringify(found)}`)
    }
    const getOrNullEdits = await quickFixForDiagnostic(client, uri,
      diagnosticsForRule(diagnostics, "optionMatchToCombinator")[0], "Replace with Option.getOrNull")
    const isSomeEdits = await quickFixForDiagnostic(client, uri,
      diagnosticsForRule(diagnostics, "optionMatchBooleanToPredicate")[0], "Replace with Option.isSome")
    const emptyToolParams = diagnosticsForRule(diagnostics, "emptySchemaStructInTool")
    assert(emptyToolParams.length === 1 && emptyToolParams[0].severity === 4 &&
      hasDiagnosticOnLine(emptyToolParams, lineNumberOf(text, "export const GetTime")),
      `Expected one emptySchemaStructInTool suggestion for the parameterless tool: ${JSON.stringify(emptyToolParams)}`)
    const emptyParamsEdits = await quickFixForDiagnostic(client, uri, emptyToolParams[0], "Replace with Tool.EmptyParams")
    const fixedText = applyTextEdits(text, [
      ...someEdits, ...noneEdits, ...mappingEdits, ...catchTagEdits, ...andThenEdits, ...yieldNowEdits, ...tapEdits,
      ...asEdits, ...flattenEdits, ...zipWithEdits, ...emptyParamsEdits, ...getOrNullEdits, ...isSomeEdits,
    ])
    assert(fixedText.includes("export const nicknameOrNull = Option.getOrNull(maybeNickname)"),
      "Expected the unwrapping Option.match to become Option.getOrNull (published since @effect/tsgo 0.79.0)")
    assert(fixedText.includes("export const hasNickname = Option.isSome(maybeNickname)"),
      "Expected the boolean Option.match to become Option.isSome (published since @effect/tsgo 0.79.0)")
    assert(fixedText.includes('Tool.make("GetTime", { parameters: Tool.EmptyParams })'),
      "Expected the empty parameter schema to become Tool.EmptyParams")
    assert(/zippedResult = Effect\.zipWith\(zipLeft, zipRight, \(count, label\) =>/.test(fixedText),
      "Expected nested flatMap/map to become Effect.zipWith after fix (published since @effect/tsgo 0.73.0)")
    assert(/constantResult = Effect\.succeed\(1\)\.pipe\(Effect\.as\("done"\)\)/.test(fixedText),
      "Expected constant mapping to become Effect.as after fix (published since @effect/tsgo 0.55.0–0.67.4)")
    assert(/flattenedResult = Effect\.succeed\(Effect\.succeed\(1\)\)\.pipe\(Effect\.flatten\)/.test(fixedText),
      "Expected identity flatMap to become Effect.flatten after fix (published since @effect/tsgo 0.55.0–0.67.4)")
    assert(fixedText.includes("export const cooperativeYield = Effect.yieldNow"), "Expected scheduler yield after fix (published since @effect/tsgo 0.52.0)")
    assert(/Effect\.tap\(\(value\) => audit\(value\)\)/.test(fixedText), "Expected tap observation after fix (published since @effect/tsgo 0.52.0)")
    assert(/Effect\.catchTag\(\s*"NotFound"/.test(fixedText), "Expected tagged recovery after fix")
    assert(fixedText.includes("Effect.andThen(constantNext)"), "Expected direct sequencing after fix")
    assert(fixedText.includes("Effect.succeedSome(42)"), "Expected direct Some constructor after fix")
    assert(fixedText.includes("Effect.succeedNone"), "Expected direct None constructor after fix")
    assert(fixedText.includes("Effect.forEach("), "Expected effectful array traversal after fix")
    client.notify("textDocument/didChange", {
      textDocument: { uri, version: 2 }, contentChanges: [{ text: fixedText }],
    })
    const fixedDiagnostics = await pullDiagnosticsWithRetries(client, uri, (candidate) =>
      diagnosticsForRule(candidate, "obsoleteSchemaImport").length === 1 &&
      diagnosticsForRule(candidate, "preferSucceedSomeOrNone").length === 0 &&
      diagnosticsForRule(candidate, "allOfMapToForEach").length === 0 &&
      diagnosticsForRule(candidate, "catchIfTagToCatchTag").length === 0 &&
      diagnosticsForRule(candidate, "flatMapIgnoredParamToAndThen").length === 0 &&
      diagnosticsForRule(candidate, "effectSleepZeroToYieldNow").length === 0 &&
      diagnosticsForRule(candidate, "flatMapToTap").length === 0 &&
      diagnosticsForRule(candidate, "mapConstToAs").length === 0 &&
      diagnosticsForRule(candidate, "flatMapIdentityToFlatten").length === 0 &&
      diagnosticsForRule(candidate, "flatMapMapToZipWith").length === 0 &&
      diagnosticsForRule(candidate, "emptySchemaStructInTool").length === 0 &&
      diagnosticsForRule(candidate, "optionMatchToCombinator").length === 0 &&
      diagnosticsForRule(candidate, "optionMatchBooleanToPredicate").length === 0)
    // This workspace deliberately includes invalid examples for other diagnostics. Preserve
    // those baseline errors while proving the new rewrites introduce none of their own.
    const errorSignatures = (items) => items.filter((diagnostic) => diagnostic.severity === 1)
      .map((diagnostic) => JSON.stringify([diagnostic.code, diagnostic.message])).sort()
    assert(JSON.stringify(errorSignatures(fixedDiagnostics)) === JSON.stringify(errorSignatures(diagnostics)),
      `Quick fixes changed baseline errors: before=${JSON.stringify(errorSignatures(diagnostics))}; after=${JSON.stringify(errorSignatures(fixedDiagnostics))}`)

    return {
      diagnostics: messages,
      codeActionTitles,
      obsoleteSchemaImport: { severity: obsolete[0].severity, suppressionOnly: true },
      appliedQuickFixes: ["Effect.succeedSome", "Effect.succeedNone", "Effect.forEach", "Effect.catchTag", "Effect.andThen", "Effect.yieldNow", "Effect.tap", "Effect.as", "Effect.flatten", "Effect.zipWith", "Tool.EmptyParams", "Option.getOrNull", "Option.isSome"],
      optInSuppressionOnly: ["preferEffectArray", "preferEffectRecord", "preferSchemaTaggedError", "apiStabilityLeak", "noStaticLayerOnService"],
      quickFixBaselineErrorCount: errorSignatures(diagnostics).length,
      executeCommands: initializeResult.capabilities?.executeCommandProvider?.commands ?? [],
      workspacePath,
    }
  } finally {
    await client.shutdown()
  }
}

async function verifyDiagnosticDirectivesWorkspace(workspacePath) {
  const filePath = path.join(workspacePath, "src", "index.ts")
  const text = await readFile(filePath, "utf8")
  const uri = pathToFileURL(filePath).href
  const workspaceUri = pathToFileURL(workspacePath).href
  const client = new LspClient(binary, ["--lsp", "--stdio"], workspacePath)
  try {
    const initializeResult = await client.request("initialize", {
      processId: process.pid,
      clientInfo: { name: "effect-jetbrains-plugin-lsp-verifier", version: "1" },
      rootPath: workspacePath,
      rootUri: workspaceUri,
      workspaceFolders: [
        {
          uri: workspaceUri,
          name: path.basename(workspacePath),
        },
      ],
      capabilities: {
        textDocument: {
          codeAction: {
            codeActionLiteralSupport: {
              codeActionKind: {
                valueSet: ["quickfix", "refactor", "source"],
              },
            },
          },
        },
      },
      workspace: {},
    })
    console.error("diagnostic directives capabilities:", JSON.stringify(initializeResult.capabilities ?? {}, null, 2))
    client.notify("initialized", {})
    client.notify("workspace/didChangeConfiguration", { settings: {} })
    client.notify("textDocument/didOpen", {
      textDocument: {
        uri,
        languageId: "typescript",
        version: 1,
        text,
      },
    })

    const diagnostics = await pullDiagnosticsWithRetries(
      client,
      uri,
      (candidateDiagnostics) => {
        const messages = diagnosticMessages(candidateDiagnostics)
        return messages.some((message) => message.includes("effect(strictEffectProvide)")) &&
          messages.some((message) => message.includes("effect(schemaSync)")) &&
          messages.some((message) => message.includes("effect(floatingEffect)"))
      },
    )
    const messages = diagnosticMessages(diagnostics)
    const strictDiagnostics = diagnosticsForRule(diagnostics, "strictEffectProvide")
    const floatingDiagnostics = diagnosticsForRule(diagnostics, "floatingEffect")

    assert(!messages.some((message) => message.includes("@effect-diagnostics directive has no effect")), "Expected all directive comments to be used")
    assert(hasDiagnosticOnLine(strictDiagnostics, lineNumberOf(text, "visible-strict")), "Expected unsuppressed strictEffectProvide diagnostic")
    assert(!hasDiagnosticOnLine(strictDiagnostics, lineNumberOf(text, "hidden-strict")), "Expected strictEffectProvide next-line directive to suppress diagnostic")
    assert(hasDiagnosticOnLine(floatingDiagnostics, lineNumberOf(text, "visible-floating")), "Expected unsuppressed floatingEffect diagnostic")
    assert(!hasDiagnosticOnLine(floatingDiagnostics, lineNumberOf(text, "hidden-floating-next-line")), "Expected floatingEffect next-line directive to suppress diagnostic")
    assert(!hasDiagnosticOnLine(floatingDiagnostics, lineNumberOf(text, "hidden-floating-section")), "Expected floatingEffect section directive to suppress diagnostic")
    assert(hasDiagnosticOnLine(floatingDiagnostics, lineNumberOf(text, "visible-floating-section")), "Expected later floatingEffect directive to re-enable diagnostic")

    const schemaDiagnostics = diagnosticsForRule(diagnostics, "schemaSync")
    assert(schemaDiagnostics.length === 1, "Expected schemaSync only on the opt-in line")
    assert(hasDiagnosticOnLine(schemaDiagnostics, lineNumberOf(text, "export const schemaOptIn")), "Expected next-line schemaSync:warning to enable the off-by-default rule")
    assert(schemaDiagnostics[0].severity === 2, "Expected schemaSync directive warning severity")
    assert(!hasDiagnosticOnLine(schemaDiagnostics, lineNumberOf(text, "export const schemaDefaultOff")), "schemaSync must be off before the directive")
    assert(!hasDiagnosticOnLine(schemaDiagnostics, lineNumberOf(text, "export const schemaAfterOptIn")), "Next-line opt-in must not leak to the following line")

    return {
      diagnostics: messages,
      schemaSyncLines: schemaDiagnostics.map((diagnostic) => diagnostic.range.start.line),
      strictEffectProvideLines: strictDiagnostics.map((diagnostic) => diagnostic.range.start.line),
      floatingEffectLines: floatingDiagnostics.map((diagnostic) => diagnostic.range.start.line),
      executeCommands: initializeResult.capabilities?.executeCommandProvider?.commands ?? [],
      workspacePath,
    }
  } finally {
    await client.shutdown()
  }
}

async function verifyFailingWorkspace(workspacePath) {
  const filePath = path.join(workspacePath, "src", "index.ts")
  const text = await readFile(filePath, "utf8")
  const uri = pathToFileURL(filePath).href
  const workspaceUri = pathToFileURL(workspacePath).href
  const client = new LspClient(binary, ["--lsp", "--stdio"], workspacePath)
  try {
    const initializeResult = await client.request("initialize", {
      processId: process.pid,
      clientInfo: { name: "effect-jetbrains-plugin-lsp-verifier", version: "1" },
      rootPath: workspacePath,
      rootUri: workspaceUri,
      workspaceFolders: [
        {
          uri: workspaceUri,
          name: path.basename(workspacePath),
        },
      ],
      capabilities: {
        textDocument: {
          codeAction: {
            codeActionLiteralSupport: {
              codeActionKind: {
                valueSet: ["quickfix", "refactor", "source"],
              },
            },
          },
        },
      },
      workspace: {},
    })
    console.error("failing capabilities:", JSON.stringify(initializeResult.capabilities ?? {}, null, 2))
    client.notify("initialized", {})
    client.notify("workspace/didChangeConfiguration", { settings: {} })
    client.notify("textDocument/didOpen", {
      textDocument: {
        uri,
        languageId: "typescript",
        version: 1,
        text,
      },
    })

    const diagnostics = await pullDiagnosticsWithRetries(
      client,
      uri,
      (candidateDiagnostics) => candidateDiagnostics.length > 0,
    )
    assert(diagnostics.length > 0, "Expected diagnostics for failing workspace")

    const codeActions = await client.request("textDocument/codeAction", {
      textDocument: { uri },
      range: diagnostics[0].range,
      context: {
        diagnostics,
      },
    })
    assert(Array.isArray(codeActions) && codeActions.length > 0, "Expected code actions for failing workspace diagnostics")

    return {
      diagnostics: diagnostics.map((diagnostic) => ({
        code: diagnostic.code,
        message: diagnostic.message,
      })),
      codeActionTitles: codeActions.map((action) => action.title),
      workspacePath,
    }
  } finally {
    await client.shutdown()
  }
}

// Mirrors the plugin's "Fix all '…' problems in file" pipeline (EffectFixAllInFileService): pull the
// file's diagnostics, keep the ones of one rule, ask for all of their quick fixes in a single
// textDocument/codeAction request, keep the fixes whose title matches the chosen one, apply the
// non-overlapping edits, and check the rule is gone while other rules are untouched.
const DISABLE_DIRECTIVE_FIX_TITLE = /^Disable \S+ for (?:this line|entire file)$/

function diagnosticKey(diagnostic) {
  const { start, end } = diagnostic.range
  return `${start.line}:${start.character}-${end.line}:${end.character}:${diagnostic.code ?? ""}`
}

async function verifyFixAllWorkspace(workspacePath) {
  const filePath = path.join(workspacePath, "src", "index.ts")
  const text = await readFile(filePath, "utf8")
  const uri = pathToFileURL(filePath).href
  const workspaceUri = pathToFileURL(workspacePath).href
  const client = new LspClient(binary, ["--lsp", "--stdio"], workspacePath)
  try {
    const initializeResult = await client.request("initialize", {
      processId: process.pid,
      clientInfo: { name: "effect-jetbrains-plugin-lsp-verifier", version: "1" },
      rootPath: workspacePath,
      rootUri: workspaceUri,
      workspaceFolders: [
        {
          uri: workspaceUri,
          name: path.basename(workspacePath),
        },
      ],
      capabilities: {
        textDocument: {
          codeAction: {
            codeActionLiteralSupport: {
              codeActionKind: {
                valueSet: ["quickfix", "refactor", "source"],
              },
            },
          },
        },
      },
      workspace: {},
    })
    console.error("fix-all capabilities:", JSON.stringify(initializeResult.capabilities ?? {}, null, 2))
    assert(initializeResult.capabilities?.diagnosticProvider, "Fix all relies on pull diagnostics (textDocument/diagnostic)")
    client.notify("initialized", {})
    client.notify("workspace/didChangeConfiguration", { settings: {} })
    client.notify("textDocument/didOpen", {
      textDocument: {
        uri,
        languageId: "typescript",
        version: 1,
        text,
      },
    })

    const rule = "missingStarInYieldEffectGen"
    const diagnostics = await pullDiagnosticsWithRetries(
      client,
      uri,
      (candidates) => diagnosticsForRule(candidates, rule).length >= 3 &&
        diagnosticsForRule(candidates, "floatingEffect").length >= 1,
    )
    const selected = diagnosticsForRule(diagnostics, rule)
    assert(selected.length === 3, `Expected three ${rule} diagnostics, received ${selected.length}`)
    assert(
      selected.every((diagnostic) => Number.isInteger(diagnostic.code) && diagnostic.code >= 377000 && diagnostic.code <= 377999),
      `Expected Effect diagnostic codes in the 377000 range; received ${JSON.stringify(selected.map((diagnostic) => diagnostic.code))}`,
    )

    // One request for every diagnostic of the rule, exactly like the plugin sends it.
    const codeActions = await client.request("textDocument/codeAction", {
      textDocument: { uri },
      range: fullDocumentRange(text),
      context: { diagnostics: selected, only: ["quickfix"] },
    })
    assert(Array.isArray(codeActions) && codeActions.length > 0, "Expected quick fixes for the selected diagnostics")

    const codemodsByDiagnostic = new Map()
    for (const action of codeActions) {
      if (action.kind && action.kind !== "quickfix" && !String(action.kind).startsWith("quickfix.")) continue
      if (DISABLE_DIRECTIVE_FIX_TITLE.test(String(action.title ?? "").trim())) continue
      for (const diagnostic of action.diagnostics ?? []) {
        const key = diagnosticKey(diagnostic)
        codemodsByDiagnostic.set(key, [...(codemodsByDiagnostic.get(key) ?? []), action])
      }
    }
    for (const diagnostic of selected) {
      assert(
        (codemodsByDiagnostic.get(diagnosticKey(diagnostic)) ?? []).length > 0,
        `Expected the server to link a codemod to the ${rule} diagnostic on line ${diagnostic.range.start.line}`,
      )
    }

    const fixTitle = codemodsByDiagnostic.get(diagnosticKey(selected[0]))[0].title
    const chosen = selected.map((diagnostic) => {
      const action = (codemodsByDiagnostic.get(diagnosticKey(diagnostic)) ?? []).find((candidate) => candidate.title === fixTitle)
      assert(action, `Expected "${fixTitle}" for the ${rule} diagnostic on line ${diagnostic.range.start.line}`)
      const edits = action.edit?.changes?.[uri] ?? action.edit?.documentChanges
        ?.filter((change) => change.textDocument?.uri === uri).flatMap((change) => change.edits) ?? []
      assert(edits.length > 0, `Expected text edits for "${fixTitle}" on line ${diagnostic.range.start.line}`)
      return edits
    })
    const fixedText = applyTextEdits(text, chosen.flat())
    assert(fixedText !== text, "Expected the merged fix-all edits to change the file")

    client.notify("textDocument/didChange", {
      textDocument: { uri, version: 2 },
      contentChanges: [{ text: fixedText }],
    })
    const remaining = await pullDiagnosticsWithRetries(
      client,
      uri,
      (candidates) => diagnosticsForRule(candidates, rule).length === 0 &&
        diagnosticsForRule(candidates, "floatingEffect").length >= 1,
    )
    assert(diagnosticsForRule(remaining, rule).length === 0, `Expected no ${rule} diagnostics after fix all`)
    assert(diagnosticsForRule(remaining, "floatingEffect").length >= 1, "Expected unrelated floatingEffect diagnostic to survive fix all")
    assert(!fixedText.includes("yield Effect.succeed("), "Expected every plain yield to be rewritten")

    return {
      rule,
      fixTitle,
      fixedDiagnostics: selected.length,
      codeActionTitles: codeActions.map((action) => action.title),
      remainingRules: [...new Set(remaining.map((diagnostic) => String(diagnostic.message ?? "").match(/effect\(([^)]+)\)\s*$/)?.[1]).filter(Boolean))],
      workspacePath,
    }
  } finally {
    await client.shutdown()
  }
}

// Native counterpart of EffectFixAllPasses: deliberately separate from the one-pass smoke above.
// The owned verifier surface cannot call the Kotlin runner; keep its pull/apply/validate/restore
// protocol visible here, and assert the failure paths actually occur with the published binary.
function errorSignatures(diagnostics) {
  const signatures = new Map()
  for (const diagnostic of diagnostics.filter((entry) => entry.severity === 1)) {
    const signature = JSON.stringify([diagnostic.code, diagnostic.message])
    signatures.set(signature, (signatures.get(signature) ?? 0) + 1)
  }
  return signatures
}

function addsErrors(before, after) {
  const baseline = errorSignatures(before)
  return [...errorSignatures(after)].some(([signature, count]) => count > (baseline.get(signature) ?? 0))
}

async function verifyFixAllSafetyCases(workspacePath) {
  const workspaceUri = pathToFileURL(workspacePath).href
  const client = new LspClient(binary, ["--lsp", "--stdio"], workspacePath)
  const cases = [
    { file: "pipe-inference.ts", rule: "missedPipeableOpportunity", outcome: "safe-rewrite" },
    { file: "nested.ts", rule: "unnecessaryPipeChain", outcome: "converged" },
    { file: "collision.ts", rule: "yieldInCallArgument", outcome: "recovered" },
    { file: "harmful.ts", rule: "catchAllToMapError", outcome: "rejected" },
    // The premise of the plugin's EffectNewSchemaClassGuard: the server reports a class whose `make`
    // returns another type than `new`, and its own fix does not type-check. If this case stops
    // finding the diagnostic, upstream compares the two types and the guard can be retired.
    { file: "self-less-schema-class.ts", rule: "newSchemaClass", outcome: "rejected" },
  ]
  const results = []
  try {
    await client.request("initialize", {
      processId: process.pid, rootUri: workspaceUri,
      workspaceFolders: [{ uri: workspaceUri, name: path.basename(workspacePath) }],
      capabilities: {
        workspace: { diagnostics: { refreshSupport: true } },
        textDocument: { codeAction: { codeActionLiteralSupport: {
          codeActionKind: { valueSet: ["quickfix"] },
        } } },
      },
    })
    client.notify("initialized", {})
    {
      // What the plugin relies on to have diagnostics applied again on the 2026.3 platform, which applies
      // them only when the server sends them (EffectLspDiagnosticsRefresh): told that an open file may
      // have changed, the server asks the client to request diagnostics again.
      const uri = pathToFileURL(path.join(workspacePath, "src", cases[0].file)).href
      const text = await readFile(fileURLToPath(uri), "utf8")
      client.notify("textDocument/didOpen", { textDocument: { uri, languageId: "typescript", version: 1, text } })
      await pullDiagnosticsWithRetries(client, uri, (entries) => entries.length > 0)
      client.serverRequests.length = 0
      client.notify("workspace/didChangeWatchedFiles", { changes: [{ uri, type: 2 }] })
      for (let attempt = 0; attempt < 40 && !client.serverRequests.includes("workspace/diagnostic/refresh"); attempt += 1) {
        await sleep(250)
      }
      assert(client.serverRequests.includes("workspace/diagnostic/refresh"),
        `Expected workspace/diagnostic/refresh after workspace/didChangeWatchedFiles; received ${JSON.stringify(client.serverRequests)}`)
      results.push({ check: "watched-files-refresh", file: cases[0].file, serverRequest: "workspace/diagnostic/refresh" })
      client.notify("textDocument/didClose", { textDocument: { uri } })
    }
    for (const testCase of cases) {
      const uri = pathToFileURL(path.join(workspacePath, "src", testCase.file)).href
      const original = await readFile(fileURLToPath(uri), "utf8")
      let text = original
      let version = 1
      let pulls = 0
      let rollbacks = 0
      let passes = 0
      let applied = 0
      let rejected = 0
      const rejectedErrors = new Set()
      let sequential = false
      const skipped = new Set()
      const change = (next) => {
        text = next
        client.notify("textDocument/didChange", {
          textDocument: { uri, version: ++version }, contentChanges: [{ text }],
        })
      }
      // No previousResultId: validation must be a full pull, including an empty error-free report.
      const pull = async () => {
        pulls += 1
        const report = await client.request("textDocument/diagnostic", { textDocument: { uri } })
        assert(report?.kind === "full" && Array.isArray(report.items), "Expected full validation diagnostics")
        return report.items
      }
      client.notify("textDocument/didOpen", {
        textDocument: { uri, languageId: "typescript", version, text },
      })
      let diagnostics = await pullDiagnosticsWithRetries(client, uri,
        (entries) => diagnosticsForRule(entries, testCase.rule).length > 0)
      const baseline = diagnostics
      assert(errorSignatures(baseline).size === 0, `${testCase.file}: fixture must start without errors: ${JSON.stringify(baseline)}`)
      const initial = diagnosticsForRule(diagnostics, testCase.rule).length
      if (testCase.outcome === "safe-rewrite") {
        assert(initial === 1 && hasDiagnosticOnLine(diagnosticsForRule(diagnostics, testCase.rule), lineNumberOf(original, "export const typedIds")),
          "Expected the pipe diagnostic only on the explicitly typed fallback")
      }
      let fixTitle
      while (passes < 64) {
        // Match production's position-independent skipped-site identity as earlier edits move sites.
        const occurrences = new Map()
        const candidates = diagnosticsForRule(diagnostics, testCase.rule).map((diagnostic) => {
          const lines = text.split("\n")
          const offset = (position) => lines.slice(0, position.line).reduce((n, line) => n + line.length + 1, 0) + position.character
          const covered = text.slice(offset(diagnostic.range.start), offset(diagnostic.range.end))
          const base = JSON.stringify([diagnostic.message, covered])
          const occurrence = (occurrences.get(base) ?? 0) + 1
          occurrences.set(base, occurrence)
          return { diagnostic, key: `${base}:${occurrence}` }
        }).filter(({ key }) => !skipped.has(key))
        if (candidates.length === 0) break
        passes += 1
        const batch = sequential ? candidates.slice(0, 1) : candidates
        const actions = await client.request("textDocument/codeAction", {
          textDocument: { uri }, range: fullDocumentRange(text),
          context: { diagnostics: batch.map(({ diagnostic }) => diagnostic), only: ["quickfix"] },
        })
        const fixes = (actions ?? []).filter((action) => !action.disabled &&
          (!action.kind || action.kind === "quickfix" || action.kind.startsWith("quickfix.")) &&
          !DISABLE_DIRECTIVE_FIX_TITLE.test(String(action.title ?? "").trim()))
        fixTitle ??= fixes[0]?.title
        const chosen = []
        let next = text
        // Retain only non-overlapping actions, as the production planner does for nested sites.
        for (const { diagnostic } of batch) {
          const action = fixes.find((candidate) => candidate.title === fixTitle &&
            candidate.diagnostics?.some((entry) => diagnosticKey(entry) === diagnosticKey(diagnostic)))
          if (!action) continue
          const edits = action.edit?.changes?.[uri] ?? action.edit?.documentChanges
            ?.filter((entry) => entry.textDocument?.uri === uri).flatMap((entry) => entry.edits) ?? []
          if (edits.length === 0) continue
          try {
            next = applyTextEdits(text, [...chosen.flat(), ...edits])
            chosen.push(edits)
          } catch (error) {
            if (error.message !== "Quick-fix edits must not overlap") throw error
          }
        }
        assert(chosen.length > 0 && next !== text, `${testCase.file}: no progress for ${fixTitle}`)
        const before = text
        change(next)
        let after
        try {
          after = await pull()
        } catch (error) {
          change(before)
          throw error
        }
        if (addsErrors(diagnostics, after)) {
          for (const signature of errorSignatures(after).keys()) rejectedErrors.add(signature)
          change(before)
          rollbacks += 1
          // Verify the actual server state after rollback, not just the local text variable.
          const restored = await pull()
          assert(!addsErrors(diagnostics, restored), `${testCase.file}: rollback left new errors`)
          assert(diagnosticsForRule(restored, testCase.rule).length === diagnosticsForRule(diagnostics, testCase.rule).length,
            `${testCase.file}: rollback did not restore rule diagnostics`)
          if (batch.length === 1) {
            skipped.add(batch[0].key)
            rejected += 1
          }
          sequential = true
        } else {
          applied += chosen.length
          diagnostics = after
        }
      }
      const finalDiagnostics = await pull()
      const remaining = diagnosticsForRule(finalDiagnostics, testCase.rule).length
      assert(!addsErrors(baseline, finalDiagnostics), `${testCase.file}: fix-all introduced errors`)
      assert(passes < 64, `${testCase.file}: fix-all did not reach a stopping point`)
      if (testCase.outcome === "safe-rewrite") {
        const originalUnsafeExpression = original.slice(original.indexOf("export const ids"), original.indexOf("export const typedIds"))
        assert(applied === 1 && remaining === 0 && rollbacks === 0 && rejected === 0 &&
          text.includes(originalUnsafeExpression) && text.includes("export const typedIds = lookup.pipe("),
          "Expected only the typed fallback to convert to pipe style without errors")
      } else if (testCase.outcome === "converged") {
        assert(passes >= 2 && remaining === 0 && rollbacks === 0, "Nested rewrites must converge over multiple validated passes")
      } else if (testCase.outcome === "recovered") {
        assert(rollbacks >= 1 && applied >= 2 && remaining === 0, "Name collision must roll back the batch and converge sequentially")
      } else {
        assert(rollbacks === 1 && rejected === 1 && applied === 0 && remaining === initial && text === original,
          "Harmful standalone fix must be rejected once and fully restored")
      }
      assert(pulls > passes, `${testCase.file}: expected repeated validation pulls`)
      results.push({ ...testCase, initial, remaining, passes, applied, rejected, rollbacks, validationPulls: pulls, rejectedErrors: [...rejectedErrors].map(JSON.parse), fixTitle })
      client.notify("textDocument/didClose", { textDocument: { uri } })
    }
    return results
  } finally {
    await client.shutdown()
  }
}

async function main() {
  await chmod(binary, 0o755).catch(() => {})
  const validOnlyValues = new Set(["all", "healthy", "failing", "new-diagnostics", "diagnostic-directives", "fix-all"])
  if (!validOnlyValues.has(only)) {
    throw new Error(`Invalid --only value: ${only}`)
  }

  // typescript@7.1.2 has gitHead 715a8bf8d11b6ffac48be74167ea8caefa09e7a7, matching the stable
  // native backend shipped as lib/tsc by @effect/tsgo@0.79.0. That release keeps TypeScript 7.0.2
  // (gitHead 2bd066d87f5bafd315be9f40889d0a60b9e58e0b) under artifacts/typescript/7.0.2/.
  // effect is pinned to the exact release current at refresh kickoff so the verifier does not drift
  // when the dist-tag advances.
  const workspaceDependencies = ["typescript@7.1.2", "effect@4.2.1"]
  const result = {}

  if (only === "all" || only === "healthy") {
    const healthyWorkspace = await copyFixtureWorkspace("healthy-workspace")
    await runCommand("npm", ["install", "--no-fund", "--no-audit", ...workspaceDependencies], healthyWorkspace)
    result.healthy = await verifyHealthyWorkspace(healthyWorkspace)
  }

  if (only === "all" || only === "failing") {
    const failingWorkspace = await copyFixtureWorkspace("failing-workspace")
    await runCommand("npm", ["install", "--no-fund", "--no-audit", ...workspaceDependencies], failingWorkspace)
    result.failing = await verifyFailingWorkspace(failingWorkspace)
  }

  if (only === "all" || only === "new-diagnostics") {
    const newDiagnosticsWorkspace = await copyFixtureWorkspace("new-diagnostics-workspace")
    await runCommand("npm", ["install", "--no-fund", "--no-audit", ...workspaceDependencies], newDiagnosticsWorkspace)
    result.newDiagnostics = await verifyNewDiagnosticsWorkspace(newDiagnosticsWorkspace)
  }

  if (only === "all" || only === "diagnostic-directives") {
    const diagnosticDirectivesWorkspace = await copyFixtureWorkspace("diagnostic-directives-workspace")
    await runCommand("npm", ["install", "--no-fund", "--no-audit", ...workspaceDependencies], diagnosticDirectivesWorkspace)
    result.diagnosticDirectives = await verifyDiagnosticDirectivesWorkspace(diagnosticDirectivesWorkspace)
  }

  if (only === "all" || only === "fix-all") {
    const fixAllWorkspace = await copyFixtureWorkspace("fix-all-workspace")
    await runCommand("npm", ["install", "--no-fund", "--no-audit", ...workspaceDependencies], fixAllWorkspace)
    result.fixAll = await verifyFixAllWorkspace(fixAllWorkspace)
    result.fixAllSafety = await verifyFixAllSafetyCases(fixAllWorkspace)
  }

  console.log(JSON.stringify(result, null, 2))
}

function verifyHelpers() {
  nodeAssert.equal(
    fixtureRootForScript(new URL("file:///tmp/project%20copy/scripts/verify-real-tsgo-lsp.mjs")),
    path.join("/tmp/project copy", "src", "test", "testData", "fixtures", "lsp"),
  )
  const cases = [
    ["string", "Layer.Layer<Cache>", "Layer.Layer<Cache>"],
    ["MarkupContent", { kind: "markdown", value: "**Layer**" }, "**Layer**"],
    ["string array", ["Layer.Layer<Cache>", "Show full graph"], "Layer.Layer<Cache>\nShow full graph"],
    ["language/value array", [{ language: "typescript", value: "Layer.Layer<Cache>" }], "Layer.Layer<Cache>"],
    ["mixed array", ["Show full graph", { language: "typescript", value: "Layer.Layer<Cache>" }], "Show full graph\nLayer.Layer<Cache>"],
  ]
  for (const [name, contents, expected] of cases) {
    nodeAssert.equal(hoverText({ contents }), expected, name)
  }
  nodeAssert.equal(hoverText(null), "")
  nodeAssert.equal(hoverText({ contents: [] }), "")
  const error = { severity: 1, code: 2451, message: "Duplicate variable", range: fullDocumentRange("x") }
  nodeAssert.equal(addsErrors([error], [{ ...error, range: fullDocumentRange("shifted\ntext") }]), false)
  nodeAssert.equal(addsErrors([error], [error, error]), true, "Count repeated error signatures")
  nodeAssert.equal(addsErrors([], [{ ...error, severity: 2 }]), false, "Warnings do not reject a pass")
  nodeAssert.equal(addsErrors([], [error]), true)
  console.log("Verifier helper regressions passed (fixture path, hover forms, error signature multiset)")
}

Promise.resolve().then(() => selfTest ? verifyHelpers() : main()).catch((error) => {
  console.error(error.stack || error.message)
  process.exit(1)
})
