import { Context, Data, Effect, Exit, Layer, Option, Schema, Scope } from "effect"
import { Tool } from "effect/ai"

// @ts-expect-error obsolete package intentionally absent, as in the upstream v4 fixture
import * as OldSchema from "@effect/schema/Schema"
export { OldSchema }

export const some = Effect.succeed(Option.some(42))
export const none = Effect.succeed(Option.none())
export const mapped = Effect.all([1, 2, 3].map((n) => Effect.succeed(n + 1)))

declare const first: Effect.Effect<number, unknown>
declare const second: Effect.Effect<string, unknown>

export const recover = Effect.fail("error").pipe(
  Effect.catch(() => Effect.succeed(42))
)

export const increment = Effect.succeed(1).pipe(
  Effect.flatMap((value) => Effect.succeed(value + 1))
)

export const dieLater = Effect.gen(function*() {
  const one = yield* first.pipe(Effect.orDie)
  const two = yield* second.pipe(Effect.orDie)

  return [one, two] as const
})

export const User = Schema.Struct({
  age: Schema.Number,
  score: Schema.NumberFromString
})

export class Point extends Schema.Class<Point>("Point")({
  x: Schema.Number,
  y: Schema.Number
}) {}

export const origin = new Point({ x: 0, y: 0 })

export const answer = Effect.sync(() => 42)

export class Label extends Schema.Opaque<Label>()(Schema.Struct({
  text: Schema.String
})) {
  render(): string {
    return "label"
  }
}

export const scope = Effect.runSync(Scope.make())

export const eventualNumber = Effect.succeed(Promise.resolve(1))

export const decodedUser = Schema.decodeUnknownSync(User)({ age: 1, score: "10" })

export const floatingInGen = Effect.gen(function*() {
  first

  return yield* second
})

class NotFound extends Data.TaggedError("NotFound")<{}> {}
class Timeout extends Data.TaggedError("Timeout")<{}> {}

declare const lookup: Effect.Effect<string, NotFound | Timeout>

export const recovered = lookup.pipe(
  Effect.catchIf(
    (error) => error._tag === "NotFound",
    () => Effect.succeed("guest")
  )
)

const constantNext = Effect.succeed("next")

export const sequenced = Effect.succeed(1).pipe(Effect.flatMap(() => constantNext))

declare const save: Effect.Effect<void, Error>
declare const rollback: Effect.Effect<void>

export const rolledBack = save.pipe(
  Effect.catch(error => rollback.pipe(Effect.andThen(Effect.fail(error))))
)

/** @stability unstable */
export const unstablePreviewApi = () => 1

/** @stability experimental */
export const experimentalPreviewApi = () => 1

export const stabilityUses = [unstablePreviewApi(), experimentalPreviewApi()]

// 0.52.0 style suggestions with quick fixes.
export const cooperativeYield = Effect.sleep(0)

declare const audit: (value: number) => Effect.Effect<void>

export const observed = Effect.succeed(1).pipe(
  Effect.flatMap((value) => audit(value).pipe(Effect.as(value)))
)

// 0.55.0–0.67.x default-on suggestions with quick fixes.
export const constantResult = Effect.succeed(1).pipe(Effect.map(() => "done"))

export const flattenedResult = Effect.succeed(Effect.succeed(1)).pipe(Effect.flatMap((inner) => inner))

// 0.68.0–0.74.x default-on suggestions: flatMapMapToZipWith has a quick fix, onExitFailureToOnError has none.
declare const zipLeft: Effect.Effect<number>
declare const zipRight: Effect.Effect<string>
export const zippedResult = Effect.flatMap(zipLeft, (count) => Effect.map(zipRight, (label) => `${label}:${count}`))

declare const loadLabel: (count: number) => Effect.Effect<string>
export const dependentResult = Effect.flatMap(zipLeft, (count) => Effect.map(loadLabel(count), (label) => `${label}:${count}`))

export const failureOnly = zipLeft.pipe(
  Effect.onExit((exit) => (Exit.isFailure(exit) ? Effect.logError("failed") : Effect.void))
)

// 0.52.0 schemaClassMissingBrand fires on `Point` above; a branded class is the control, and the
// 0.54.0 schemaClassObjectLiteral warning fires on the spread copy.
export class BrandedPoint extends Schema.Class<BrandedPoint, { readonly brand: unique symbol }>("BrandedPoint")({
  x: Schema.Number
}) {}

export const brandedOrigin = BrandedPoint.make({ x: 0 })

export const copiedPoint: BrandedPoint = { ...brandedOrigin }

interface ToolNotFoundPayload {
  readonly name: string
}

class ToolNotFound extends Data.TaggedError("ToolNotFound")<ToolNotFoundPayload> {}

export const toolError = new ToolNotFound({ name: "search" })

export class Greeter extends Context.Service<Greeter, { readonly greeting: string }>()("Greeter") {
  static Test = Layer.succeed(this, { greeting: "hello" })
}

export const greeterTest = Layer.succeed(Greeter, { greeting: "hello" })

export const GetTime = Tool.make("GetTime", { parameters: Schema.Struct({}) })
export const Search = Tool.make("Search", { parameters: Schema.Struct({ query: Schema.String }) })

declare global {
  var process: { env: Record<string, string | undefined> }
}

export const envRead = process.env.APP_MODE
process.env.APP_MODE = "test"
delete process.env.TEMP_TOKEN

export const envInEffect = Effect.gen(function*() {
  process.env.APP_MODE ??= "test"
  delete process.env.TEMP_TOKEN
  return process.env.APP_MODE
})

// Published in 0.79.0: default-on Option.match suggestions with rewrites.
declare const maybeNickname: Option.Option<string>

export const nicknameOrNull = Option.match(maybeNickname, {
  onNone: () => null,
  onSome: (name) => name
})

export const hasNickname = Option.match(maybeNickname, {
  onNone: () => false,
  onSome: () => true
})

// Opt-in rules enabled through tsconfig diagnosticSeverity: preferEffectArray and preferEffectRecord
// (0.52.0, effect-native preset) and preferSchemaTaggedError (0.52.0, also fires on the
// Data.TaggedError classes above).
const numbers = [1, 2, 3]

export const firstLarge = numbers.find((n) => n > 1)

export const scoreEntries = Object.entries({ alice: 1 })

/** @stability experimental */
export interface ExperimentalShape {
  readonly value: string
}

// @effect-diagnostics apiStabilityLeak:warning
export interface StableShape {
  readonly leaked: ExperimentalShape
}
