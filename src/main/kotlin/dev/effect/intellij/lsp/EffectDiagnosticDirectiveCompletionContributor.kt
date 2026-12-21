package dev.effect.intellij.lsp

import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionProvider
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.patterns.PlatformPatterns
import com.intellij.psi.PsiComment
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.util.ProcessingContext
import dev.effect.intellij.core.EffectPluginConstants

/**
 * Completes rule names and severities inside `// @effect-diagnostics[-next-line] rule:severity`
 * directive comments. `@effect/tsgo` already provides "Disable <rule>" code actions; this covers the
 * hand-authoring path the LSP does not.
 */
class EffectDiagnosticDirectiveCompletionContributor : CompletionContributor() {
    init {
        extend(
            CompletionType.BASIC,
            PlatformPatterns.psiElement(),
            object : CompletionProvider<CompletionParameters>() {
                override fun addCompletions(
                    parameters: CompletionParameters,
                    context: ProcessingContext,
                    result: CompletionResultSet,
                ) {
                    val extension = parameters.originalFile.virtualFile?.extension
                    if (extension !in EffectPluginConstants.SUPPORTED_TYPESCRIPT_EXTENSIONS) {
                        return
                    }

                    val document = parameters.editor.document
                    val offset = parameters.offset.coerceIn(0, document.textLength)
                    val lineStart = document.getLineStartOffset(document.getLineNumber(offset))
                    val linePrefix = document.charsSequence.subSequence(lineStart, offset).toString()
                    val completion = completionFor(linePrefix) ?: return
                    val markerOffset = lineStart + linePrefix.lastIndexOf(DIRECTIVE_MARKER)
                    val element = parameters.originalFile.findElementAt(markerOffset) ?: return
                    val comment = PsiTreeUtil.getParentOfType(element, PsiComment::class.java, false) ?: return
                    if (offset > comment.textRange.endOffset || linePrefix.substringAfterLast(DIRECTIVE_MARKER).contains("*/")) return

                    val scoped = result.withPrefixMatcher(completion.prefix)
                    when (completion.kind) {
                        DirectiveCompletionKind.SEVERITY -> SEVERITIES.forEach { severity ->
                            scoped.addElement(LookupElementBuilder.create(severity).withTypeText("Effect severity"))
                        }

                        DirectiveCompletionKind.RULE -> RULE_NAMES.forEach { rule ->
                            scoped.addElement(LookupElementBuilder.create(rule).withTypeText("Effect rule"))
                        }
                    }
                }
            },
        )
    }

    enum class DirectiveCompletionKind { RULE, SEVERITY }

    data class DirectiveCompletion(val kind: DirectiveCompletionKind, val prefix: String)

    companion object {
        private const val DIRECTIVE_MARKER = "@effect-diagnostics"
        private const val RULE_TOKEN_CHARS = "-_*/."

        val SEVERITIES: List<String> = listOf("off", "warning", "error", "suggestion", "message", "skip-file")

        /**
         * Decides, from the text on the current line up to the caret, whether to complete a rule name
         * or a severity, and the token prefix to match. Returns null when the line is not an
         * `@effect-diagnostics` directive. Kept pure so it can be unit-tested without the platform.
         */
        fun completionFor(linePrefix: String): DirectiveCompletion? {
            if (!linePrefix.contains(DIRECTIVE_MARKER)) {
                return null
            }
            val token = linePrefix.takeLastWhile { it.isLetterOrDigit() || it in RULE_TOKEN_CHARS }
            val lastColon = linePrefix.lastIndexOf(':')
            val lastSeparator = maxOf(linePrefix.lastIndexOf(' '), linePrefix.lastIndexOf('\t'))
            val kind = if (lastColon > lastSeparator) DirectiveCompletionKind.SEVERITY else DirectiveCompletionKind.RULE
            return DirectiveCompletion(kind, token)
        }

        // Effect language-service rule names shipped by @effect/tsgo (internal/rules), for directive
        // authoring. Category/target labels (Correctness, Style, Number, …) are intentionally excluded.
        val RULE_NAMES: List<String> = listOf(
            "abortControllerInEffect", "acquireReleaseDisposable", "allOfMapToForEach", "anyUnknownInErrorContext",
            "apiStabilityLeak", "asyncFunction", "catchAllTagDispatchToCatchTag", "catchAllToMapError",
            "catchChainToFirstSuccessOf", "catchConditionalRefailToCatchIf", "catchDieToOrDie", "catchIfTagToCatchTag",
            "catchRefailToTapError", "catchTagToCatchReason", "catchToIgnore", "catchToOrElseSucceed",
            "catchUnfailableEffect", "classSelfMismatch", "cryptoRandomUUID", "cryptoRandomUUIDInEffect",
            "deterministicKeys", "duplicatePackage", "effectDoNotation", "effectFnIife", "effectFnImplicitAny",
            "effectFnOpportunity", "effectGenUsesAdapter", "effectInFailure", "effectInVoidSuccess", "effectMapFlatten",
            "effectMapVoid", "effectSleepZeroToYieldNow", "effectSucceedWithUndefined", "effectSucceedWithVoid",
            "effectTryWithoutCatch", "emptySchemaStructInTool", "errorPayloadShadowsName", "experimentalApiUsage",
            "extendsNativeError",
            "failCauseToConstructor", "flatMapConditionalToFilterOrFail", "flatMapIdentityToFlatten",
            "flatMapIgnoredParamToAndThen", "flatMapMapToZipWith", "flatMapProvideServiceToProvideServiceEffect",
            "flatMapToMap", "flatMapToTap", "floatingEffect", "floatingEffectInVitest", "forLoopPushToForEach",
            "genericEffectServices", "globalConsole", "globalConsoleInEffect", "globalDate", "globalDateInEffect",
            "globalErrorInEffectCatch", "globalErrorInEffectFailure", "globalFetch", "globalFetchInEffect",
            "globalJson", "globalJsonInEffect", "globalRandom", "globalRandomInEffect", "globalTimers",
            "globalTimersInEffect", "instanceOfSchema", "layerMergeAllWithDependencies", "lazyEffect",
            "lazyPromiseInEffectSync", "leakingRequirements", "manualMetricTapToTrack", "mapConstToAs",
            "mapMapErrorToMapBoth", "mapSomeCatchNoSuchElement", "mapSomeToAsSome", "matchBooleanToIsSuccess",
            "matchEffectToMapBoth", "matchEffectToMatch", "matchToResultOrOption", "missedPipeableOpportunity",
            "missingConcurrencyOption", "missingEffectContext", "missingEffectError", "missingEffectServiceDependency",
            "missingLayerContext", "missingPipeableSignature", "missingReturnYieldStar", "missingStarInYieldEffectGen",
            "multipleCatchTag", "multipleEffectProvide", "nestedEffectGenYield", "newPromise", "newSchemaClass",
            "noStaticLayerOnService", "nodeBuiltinImport", "nonObjectEffectServiceType", "obsoleteMatchImport", "obsoleteSchemaImport",
            "onExitFailureToOnError", "optionMatchBooleanToPredicate", "optionMatchToCombinator", "optionMatchToFromOption",
            "outdatedApi", "overriddenSchemaConstructor",
            "preferBarrelImport", "preferEffectArray", "preferEffectNumber", "preferEffectRecord", "preferEffectString",
            "preferNamespaceImport", "preferSchemaOverJson", "preferSchemaTaggedError", "preferSchemaTypeProperty",
            "preferSucceedSomeOrNone", "preferTypedSchemaDecoder", "preferUnsafeConstructor", "processEnv",
            "processEnvInEffect", "promiseAllInEffect", "promiseInEffectSuccess", "promiseRaceInEffect",
            "provideLayerSucceedToProvideService", "provideMergeAllToArray", "raceFirstWithSleepToTimeout",
            "redundantMapError", "redundantOrDie", "redundantSchemaTagIdentifier", "resultMatchToFromResult",
            "returnEffectInGen", "runEffectInsideEffect", "runOfExitToRunExit", "schemaClassMissingBrand",
            "schemaClassObjectLiteral", "schemaLiteralNonFinite", "schemaNumber", "schemaOpaqueInstanceMember",
            "schemaStructWithTag", "schemaSync", "schemaSyncInEffect", "schemaUnionOfLiterals", "scopeInLayerEffect",
            "serviceNotAsClass", "sqlTaggedRowTypeToSqlSchema", "strictBooleanExpressions", "strictEffectProvide",
            "suspendFailToFailSync", "syncToSucceed", "timeoutCatchTagToTimeoutOrElse", "tryCatchInEffectGen",
            "typeUnionToSchemaUnion", "unknownInEffectCatch", "unnecessaryArrowBlock", "unnecessaryEffectGen",
            "unnecessaryFailYieldableError", "unnecessaryPipe", "unnecessaryPipeChain", "unnecessaryTypeofType",
            "unsafeEffectTypeAssertion", "unstableApiUsage", "yieldInCallArgument",
        )
    }
}
