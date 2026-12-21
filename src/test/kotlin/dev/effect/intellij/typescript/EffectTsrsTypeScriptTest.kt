package dev.effect.intellij.typescript

import com.intellij.lang.typescript.lsp.TypeScriptGoPackageInfo
import com.intellij.lang.typescript.lsp.getTypeScriptGoPackageInfo
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.io.NioFiles
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText

class EffectTsrsTypeScriptTest : BasePlatformTestCase() {
    private lateinit var root: Path
    private val platform = TsrsPlatform("linux", "x64")

    override fun setUp() {
        super.setUp()
        // Canonical path: macOS temp dirs resolve through /private/var, which VFS root checks see.
        root = Files.createTempDirectory("effect-tsrs-test").toRealPath()
        VfsRootAccess.allowRootAccess(testRootDisposable, root.toString())
    }

    override fun tearDown() {
        try {
            NioFiles.deleteRecursively(root)
        } finally {
            super.tearDown()
        }
    }

    fun testTypeScriptVersionComesFromTheTsrsVersionSuffix() {
        assertEquals("7.1.0-beta", EffectTsrsLocator.typeScriptVersionOf("0.22.0-ts7.1.0-beta"))
        assertEquals("7.1.0", EffectTsrsLocator.typeScriptVersionOf("0.30.0-ts7.1.0"))
        assertNull(EffectTsrsLocator.typeScriptVersionOf("0.22.0"))
        assertTrue(EffectTsrsLocator.versionOrder.compare("0.67.4", "0.9.0") > 0)
    }

    /** tsrs 7.1.0-beta.tsrs2 (2026-11) put the TypeScript version first; `@effect/tsgo` 0.72+ ships several builds. */
    fun testTypeScriptVersionComesFromTheTsrsBuildNumberScheme() {
        assertEquals("7.1.0-beta", EffectTsrsLocator.typeScriptVersionOf("7.1.0-beta.tsrs7"))
        assertEquals("7.1.0", EffectTsrsLocator.typeScriptVersionOf("7.1.0.tsrs12"))
        assertEquals("7.1.0", EffectTsrsLocator.typeScriptVersionOf("7.1.0-tsrs12"))
        assertEquals("7.2.0-dev.20270101.1", EffectTsrsLocator.typeScriptVersionOf("7.2.0-dev.20270101.1.tsrs3"))
        assertNull(EffectTsrsLocator.typeScriptVersionOf("7.1.0-beta"))
        assertNull(EffectTsrsLocator.typeScriptVersionOf("7.1.0-rc.3"))
        val order = EffectTsrsLocator.versionOrder
        assertTrue(order.compare("7.1.0-beta.tsrs10", "7.1.0-beta.tsrs9") > 0)
        assertTrue(order.compare("7.1.0-beta.tsrs2", "0.25.0-ts7.1.0-beta") > 0)
        assertTrue(order.compare("7.1.0.tsrs1", "7.1.0-beta.tsrs9") > 0)
        assertTrue(order.compare("7.1.1-beta.tsrs1", "7.1.0.tsrs9") > 0)
        assertTrue(order.compare("7.2.0-dev.20270101.10.tsrs1", "7.2.0-dev.20270101.9.tsrs1") > 0)
        assertTrue(order.compare("7.2.0-rc.tsrs1", "7.2.0-beta.tsrs9") > 0)
        assertTrue(order.compare("7.1.0-rc.3", "7.1.0-beta.tsrs9") > 0)
        assertTrue(order.compare("7.1.0-rc.10", "7.1.0-rc.3") > 0)
        assertTrue(order.compare("7.1.0", "7.1.0-rc.10") > 0)
    }

    fun testPicksTheNewestTsrsBuildShippedInTheEffectTsgoPackage() {
        val workspace = Files.createTempDirectory("effect-tsrs-builds")
        try {
            val artifacts = workspace.resolve("node_modules/@effect/tsgo-linux-x64/artifacts/tsrs")
            artifact(artifacts.resolve("7.1.0-beta.tsrs2"))
            artifact(artifacts.resolve("7.1.0-beta.tsrs4"))
            val newest = artifact(artifacts.resolve("7.1.0-beta.tsrs10"))
            val found = EffectTsrsLocator.find(workspace, null, TsrsPlatform("linux", "x64")).single()
            assertEquals(newest.resolve("tsrs"), found.executable)
            assertEquals("7.1.0-beta", found.typeScriptVersion)
            assertEquals("7.1.0-beta.tsrs10", found.tsrsVersion)
            assertTrue(found.effectPatched)
        } finally {
            workspace.toFile().deleteRecursively()
        }
    }

    fun testPrefersTheStockOriginalOverAPatchedWorkspaceTsrs() {
        val packageRoot = tsrsPackage(root.resolve("workspace/node_modules/@tsrs/linux-x64-gnu"))
        Files.writeString(packageRoot.resolve("tsrs.original"), "stock")

        val candidate = EffectTsrsLocator.find(root.resolve("workspace"), null, platform).single()

        assertEquals(packageRoot.resolve("tsrs.original"), candidate.executable)
        assertEquals("7.1.0-beta", candidate.typeScriptVersion)
        assertEquals(TsrsSource.WORKSPACE_TSRS_PACKAGE, candidate.source)
        assertFalse(candidate.effectPatched)
    }

    fun testReadsThePortedTypeScriptVersionFromTheWorkspaceTsrsPackage() {
        val workspace = root.resolve("workspace")
        val packageRoot = tsrsPackage(workspace.resolve("node_modules/@tsrs/linux-x64-gnu"))
        val original = Files.writeString(packageRoot.resolve("tsrs.original"), "stock")
        for (version in listOf("7.1.0-rc.3", "7.1.0")) {
            Files.writeString(
                packageRoot.resolve("package.json"),
                """{"name":"@tsrs/linux-x64-gnu","version":"$version","tsrs":{"typescriptVersion":"7.1.1-rc"}}""",
            )

            val found = EffectTsrsLocator.find(workspace, null, platform).single()

            assertEquals(original, found.executable)
            assertEquals("7.1.1-rc", found.typeScriptVersion)
            assertEquals(version, found.tsrsVersion)
            assertEquals(TsrsSource.WORKSPACE_TSRS_PACKAGE, found.source)
            assertFalse(found.effectPatched)
        }
    }

    fun testSkipsWorkspaceTsrsWithoutAUsablePortedTypeScriptVersion() {
        val workspace = root.resolve("workspace")
        val packageRoot = tsrsPackage(workspace.resolve("node_modules/@tsrs/linux-x64-gnu"))
        for (tsrs in listOf("{}", """{"typescriptVersion":7}""", """{"typescriptVersion":"7.1"}""")) {
            Files.writeString(packageRoot.resolve("package.json"), """{"version":"7.1.0-rc.3","tsrs":$tsrs}""")

            assertTrue(EffectTsrsLocator.find(workspace, null, platform).isEmpty())
        }
    }

    fun testFindsTheNewestUsableTsrsReleaseInTheEffectTsgoWorkspacePackage() {
        val workspace = root.resolve("workspace")
        val packageRoot = workspace.resolve("node_modules/@effect/tsgo-linux-x64")
        val artifacts = packageRoot.resolve("artifacts/tsrs")
        artifact(artifacts.resolve("7.1.0-beta.tsrs7"))
        artifact(artifacts.resolve("7.1.0-rc.1"))
        val newest = artifact(artifacts.resolve("7.1.0-rc.3"))
        artifact(artifacts.resolve("7.1.0-rc.9"))
        artifact(artifacts.resolve("7.1.0-rc.10"))
        Files.createDirectories(artifacts.resolve("7.1.0-rc.11"))
        tsrsManifest(
            packageRoot,
            """
            "7.1.0-rc.1":{"typescript":{"version":"7.1.1-rc"}},
            "7.1.0-rc.3":{"typescript":{"version":"7.1.1-rc"}},
            "7.1.0-rc.10":{"typescript":{"version":"invalid"}},
            "7.1.0-rc.11":{"typescript":{"version":"7.1.2-rc"}}
            """.trimIndent(),
        )

        val found = EffectTsrsLocator.find(workspace, null, platform).single()

        assertEquals(newest.resolve("tsrs"), found.executable)
        assertEquals("7.1.1-rc", found.typeScriptVersion)
        assertEquals("7.1.0-rc.3", found.tsrsVersion)
        assertEquals(TsrsSource.WORKSPACE_EFFECT_TSGO_PACKAGE, found.source)
        assertTrue(found.effectPatched)
    }

    fun testFindsTsrsInBothManagedPackageLayoutsAndUsesEachPackagesMetadata() {
        val cache = root.resolve("cache")
        val wrapped = cache.resolve("0.78.0/@effect/tsgo-linux-x64/package")
        val flat = cache.resolve("0.77.0/@effect/tsgo-linux-x64")
        val unlisted = cache.resolve("0.79.0/@effect/tsgo-linux-x64/package")
        val wrappedArtifact = artifact(wrapped.resolve("artifacts/tsrs/7.1.0-rc.3"))
        val flatArtifact = artifact(flat.resolve("artifacts/tsrs/7.1.0-rc.1"))
        artifact(unlisted.resolve("artifacts/tsrs/7.1.0-rc.3"))
        tsrsManifest(wrapped, """"7.1.0-rc.3":{"typescript":{"version":"7.1.1-rc"}}""")
        tsrsManifest(flat, """"7.1.0-rc.1":{"typescript":{"version":"7.1.1-rc"}}""")

        val found = EffectTsrsLocator.find(root.resolve("workspace"), cache, platform)

        assertEquals(listOf(wrappedArtifact.resolve("tsrs"), flatArtifact.resolve("tsrs")), found.map { it.executable })
        assertEquals(listOf("7.1.1-rc", "7.1.1-rc"), found.map { it.typeScriptVersion })
        assertTrue(found.all { it.source == TsrsSource.MANAGED_EFFECT_TSGO_CACHE && it.effectPatched })
    }

    fun testFindsWorkspacePackagesBeforeTheEffectTsgoArtifactAndTheManagedCache() {
        val workspace = root.resolve("workspace")
        tsrsPackage(workspace.resolve("node_modules/@tsrs/linux-x64-musl"))
        tsrsPackage(workspace.resolve("node_modules/@tsrs/linux-x64-gnu"))
        tsrsPackage(workspace.resolve("node_modules/@tsrs/darwin-arm64"))
        artifact(workspace.resolve("node_modules/@effect/tsgo-linux-x64/artifacts/tsrs/0.22.0-ts7.1.0-beta"))
        val cache = root.resolve("cache")
        artifact(cache.resolve("0.9.0/@effect/tsgo-linux-x64/package/artifacts/tsrs/0.10.0-ts7.1.0-dev"))
        artifact(cache.resolve("0.67.4/@effect/tsgo-linux-x64/package/artifacts/tsrs/0.22.0-ts7.1.0-beta"))

        val candidates = EffectTsrsLocator.find(workspace, cache, platform)

        assertEquals(
            listOf(
                "@tsrs/linux-x64-gnu" to TsrsSource.WORKSPACE_TSRS_PACKAGE,
                "tsgo-linux-x64" to TsrsSource.WORKSPACE_EFFECT_TSGO_PACKAGE,
                "0.67.4" to TsrsSource.MANAGED_EFFECT_TSGO_CACHE,
                "0.9.0" to TsrsSource.MANAGED_EFFECT_TSGO_CACHE,
            ),
            candidates.map { candidate ->
                val path = candidate.executable.toString().replace('\\', '/')
                val marker = listOf("@tsrs/linux-x64-gnu", "@tsrs/linux-x64-musl", "/0.67.4/", "/0.9.0/", "tsgo-linux-x64").first { path.contains(it) }.trim('/')
                marker to candidate.source
            },
        )
        assertTrue(candidates.filter { it.source != TsrsSource.WORKSPACE_TSRS_PACKAGE }.all { it.effectPatched })
    }

    fun testPrefersTheMuslBuildOnMuslHosts() {
        val workspace = root.resolve("workspace")
        tsrsPackage(workspace.resolve("node_modules/@tsrs/linux-x64-gnu"))
        tsrsPackage(workspace.resolve("node_modules/@tsrs/linux-x64-musl"))

        val candidate = EffectTsrsLocator.find(workspace, null, TsrsPlatform("linux", "x64", musl = true)).first()

        assertTrue(candidate.executable.toString().replace('\\', '/').contains("@tsrs/linux-x64-musl"))
    }

    fun testIncompatibleLibcFallsBackToEffectArtifact() {
        for (musl in listOf(false, true)) {
            val workspace = root.resolve("fallback-$musl")
            tsrsPackage(workspace.resolve("node_modules/@tsrs/linux-x64-${if (musl) "gnu" else "musl"}"))
            val fallback = artifact(workspace.resolve("node_modules/@effect/tsgo-linux-x64/artifacts/tsrs/0.22.0-ts7.1.0-beta"))
            val candidates = EffectTsrsLocator.find(workspace, null, TsrsPlatform("linux", "x64", musl))
            assertEquals(1, candidates.size)
            assertEquals(fallback.resolve("tsrs"), candidates.first().executable)
        }
    }

    fun testRebuildingReplacesThePackageWithoutLeavingStagingDirectories() {
        val first = artifact(root.resolve("tsrs-install"))
        val candidate = TsrsCandidate(first.resolve("tsrs"), "7.1.0-beta", "0.22.0-ts7.1.0-beta", TsrsSource.WORKSPACE_TSRS_PACKAGE, false)
        val generated = root.resolve("generated")

        EffectTsrsTypeScriptPackage.create(generated, candidate, platform)
        Files.delete(first.resolve("lib.es5.d.ts"))
        val packageDirectory = EffectTsrsTypeScriptPackage.create(generated, candidate, platform)

        val lib = EffectTsrsTypeScriptPackage.linkedExecutable(packageDirectory, platform)!!.parent
        assertFalse(Files.exists(lib.resolve("lib.es5.d.ts")))
        assertTrue(Files.exists(lib.resolve("lib.d.ts")))
        assertEquals(1, Files.list(generated).use { it.count() })
    }

    fun testConcurrentBuildsOfTheSamePackageBothSucceed() {
        val install = artifact(root.resolve("tsrs-install"))
        val candidate = TsrsCandidate(install.resolve("tsrs"), "7.1.0-beta", "0.22.0-ts7.1.0-beta", TsrsSource.WORKSPACE_TSRS_PACKAGE, false)
        val generated = root.resolve("generated")
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        try {
            val results = (1..8).map { pool.submit<Path> { EffectTsrsTypeScriptPackage.create(generated, candidate, platform) } }.map { it.get() }

            assertEquals(1, results.distinct().size)
            assertEquals("tsrs-binary", EffectTsrsTypeScriptPackage.linkedExecutable(results.first(), platform)!!.readText())
            assertEquals(1, Files.list(generated).use { it.count() })
        } finally {
            pool.shutdownNow()
        }
    }

    fun testGeneratedPackageIsRecognizedByWebStormsTypeScriptGoDetection() {
        val tsrsRoot = artifact(root.resolve("tsrs-install"))
        val candidate = TsrsCandidate(tsrsRoot.resolve("tsrs"), "7.1.0-beta", "0.22.0-ts7.1.0-beta", TsrsSource.WORKSPACE_TSRS_PACKAGE, false)
        val current = TsrsPlatform.current() ?: return

        val packageDirectory = preparePublished(candidate, current)
        // Re-running is idempotent and replaces the previous links.
        assertEquals(packageDirectory, preparePublished(candidate, current))

        val linked = EffectTsrsTypeScriptPackage.linkedExecutable(packageDirectory, current)!!
        assertEquals("tsrs-binary", linked.readText())
        assertEquals("lib", linked.resolveSibling("lib.d.ts").readText())
        assertTrue(packageDirectory.resolve("package.json").readText().contains("\"version\" : \"7.1.0-beta\""))

        val info = getTypeScriptGoPackageInfo(FileUtil.toSystemIndependentName(packageDirectory.toString()))
        assertNotNull("WebStorm did not recognize the generated package as TypeScript 7", info)
        info as TypeScriptGoPackageInfo
        assertEquals(current.typeScriptExecutableName, info.binaryExecutable.name)
        assertEquals("7.1.0-beta", info.version?.rawVersion)
        assertEquals(
            linked.toRealPath(),
            Path.of(info.binaryExecutable.path).toRealPath(),
        )
    }

    fun testRegenerationPublishesNewVersionAtTheSameExecutablePath() {
        val current = TsrsPlatform.current() ?: return
        val install = artifact(root.resolve("tsrs-install"))
        val candidate = TsrsCandidate(install.resolve("tsrs"), "7.1.0-beta", "0.22.0-ts7.1.0-beta", TsrsSource.WORKSPACE_TSRS_PACKAGE, false)
        val directory = preparePublished(candidate, current)
        val path = FileUtil.toSystemIndependentName(directory.toString())
        assertEquals("7.1.0-beta", getTypeScriptGoPackageInfo(path)?.version?.rawVersion)
        assertEquals(directory, preparePublished(candidate.copy(typeScriptVersion = "7.2.0"), current))
        assertEquals("7.2.0", getTypeScriptGoPackageInfo(path)?.version?.rawVersion)
    }

    private fun preparePublished(candidate: TsrsCandidate, current: TsrsPlatform): Path {
        val task = com.intellij.openapi.application.ApplicationManager.getApplication().executeOnPooledThread<Path> {
            EffectTsrsTypeScriptPackage.prepare(root.resolve("generated"), candidate, current)
        }
        com.intellij.testFramework.PlatformTestUtil.waitWithEventsDispatching("Package preparation", { task.isDone }, 20)
        return task.get()
    }

    fun testSwitchMutatesSettingsAndRestartsOnceAndFailurePreservesSettings() {
        val settings = com.intellij.lang.typescript.compiler.TypeScriptCompilerSettings.getSettings(project)
        val previousType = settings.versionType
        val previousDirectory = settings.typeScriptServiceDirectory
        val previousUseService = settings.useService
        val manager = com.intellij.openapi.actionSystem.ActionManager.getInstance()
        val actionId = "TypeScript.Restart.Service"
        val previousAction = manager.getAction(actionId)
        var restarts = 0
        if (previousAction != null) manager.unregisterAction(actionId)
        manager.registerAction(actionId, object : com.intellij.openapi.actionSystem.AnAction() {
            override fun actionPerformed(e: com.intellij.openapi.actionSystem.AnActionEvent) {
                assertSame(project, e.project)
                restarts++
            }
        })
        try {
            val install = artifact(root.resolve("tsrs-switch"))
            val candidate = TsrsCandidate(install.resolve("tsrs"), "7.1.0-beta", "0.22.0-ts7.1.0-beta", TsrsSource.WORKSPACE_TSRS_PACKAGE, false)
            val service = EffectWebStormTypeScriptService(project)
            var result: Result<TsrsCandidate>? = null
            service.switchToTsrs(
                preparePackage = { candidate to EffectTsrsTypeScriptPackage.prepare(root.resolve("generated"), candidate, TsrsPlatform.current()!!) },
                reportResult = {}, onDone = { result = it },
            )
            com.intellij.testFramework.PlatformTestUtil.waitWithEventsDispatching("Switch completion", { result != null && restarts == 1 }, 20)
            assertTrue(result!!.isSuccess)
            assertEquals(com.intellij.lang.typescript.compiler.TypeScriptCompilerSettings.TypeScriptCompilerVersionType.SERVICE_DIRECTORY, settings.versionType)
            val expected = EffectTsrsTypeScriptPackage.packageDirectory(root.resolve("generated"), candidate)
            assertEquals(FileUtil.toSystemIndependentName(expected.toString()), settings.typeScriptServiceDirectory)
            assertTrue(settings.useService)
            result = null
            service.switchToTsrs(preparePackage = { error("No candidate") }, reportResult = {}, onDone = { result = it })
            com.intellij.testFramework.PlatformTestUtil.waitWithEventsDispatching("Failed switch completion", { result != null }, 20)
            assertTrue(result!!.isFailure)
            assertEquals(FileUtil.toSystemIndependentName(expected.toString()), settings.typeScriptServiceDirectory)
            assertEquals(com.intellij.lang.typescript.compiler.TypeScriptCompilerSettings.TypeScriptCompilerVersionType.SERVICE_DIRECTORY, settings.versionType)
            assertTrue(settings.useService)
            assertEquals(1, restarts)
            result = null
            service.switchToTsrs(
                preparePackage = { candidate to root.resolve("should-not-activate") },
                beforeApply = { throw com.intellij.openapi.options.ConfigurationException("Pending TypeScript settings are invalid") },
                reportResult = {}, onDone = { result = it },
            )
            com.intellij.testFramework.PlatformTestUtil.waitWithEventsDispatching("Validation failure", { result != null }, 20)
            assertTrue(result!!.isFailure)
            assertEquals(FileUtil.toSystemIndependentName(expected.toString()), settings.typeScriptServiceDirectory)
            assertEquals(1, restarts)
        } finally {
            manager.unregisterAction(actionId)
            if (previousAction != null) manager.registerAction(actionId, previousAction)
            settings.versionType = previousType
            settings.typeScriptServiceDirectory = previousDirectory
            settings.useService = previousUseService
        }
    }

    fun testTypeScriptRestartUsesOriginatingProjectAfterFocusChanges() {
        val settings = com.intellij.lang.typescript.compiler.TypeScriptCompilerSettings.getSettings(project)
        val oldDirectory = settings.typeScriptServiceDirectory
        val oldType = settings.versionType
        val oldUse = settings.useService
        val manager = com.intellij.openapi.actionSystem.ActionManager.getInstance()
        val actionId = "TypeScript.Restart.Service"
        val previous = manager.getAction(actionId)
        if (previous != null) manager.unregisterAction(actionId)
        var restarts = 0
        manager.registerAction(actionId, object : com.intellij.openapi.actionSystem.AnAction() {
            override fun actionPerformed(e: com.intellij.openapi.actionSystem.AnActionEvent) {
                assertSame(project, e.project)
                restarts++
            }
        })
        val ambient = com.intellij.ide.DataManager.getInstance() as com.intellij.ide.impl.HeadlessDataManager
        val otherProject = com.intellij.openapi.project.ProjectManager.getInstance().defaultProject
        assertNotSame(project, otherProject)
        val candidate = TsrsCandidate(root.resolve("tsrs"), "7.1.0", "0.30.0-ts7.1.0", TsrsSource.WORKSPACE_TSRS_PACKAGE, false)
        try {
            for ((index, focused) in listOf(otherProject, null).withIndex()) {
                ambient.setTestDataProvider({ id -> if (com.intellij.openapi.actionSystem.CommonDataKeys.PROJECT.`is`(id)) focused else null }, testRootDisposable)
                assertSame(focused, com.intellij.openapi.actionSystem.CommonDataKeys.PROJECT.getData(ambient.dataContext))
                var done = false
                EffectWebStormTypeScriptService(project).switchToTsrs(
                    preparePackage = { candidate to root.resolve("package-$index") }, reportResult = {},
                    onDone = { assertTrue(it.isSuccess); done = true },
                )
                com.intellij.testFramework.PlatformTestUtil.waitWithEventsDispatching("Originating project restart", { done && restarts == index + 1 }, 20)
            }
        } finally {
            manager.unregisterAction(actionId)
            if (previous != null) manager.registerAction(actionId, previous)
            settings.typeScriptServiceDirectory = oldDirectory
            settings.versionType = oldType
            settings.useService = oldUse
        }
    }

    private fun tsrsPackage(packageRoot: Path): Path {
        Files.createDirectories(packageRoot)
        Files.writeString(packageRoot.resolve("package.json"), """{"name":"@tsrs/${packageRoot.fileName}","version":"0.22.0-ts7.1.0-beta"}""")
        Files.writeString(packageRoot.resolve("tsrs"), "patched")
        return packageRoot
    }

    private fun tsrsManifest(packageRoot: Path, entries: String) {
        val libRoot = Files.createDirectories(packageRoot.resolve("lib"))
        Files.writeString(
            libRoot.resolve("upstream.json"),
            """{"schemaVersion":5,"tags":{"tsrs":{"latest":"7.1.0-rc.3"}},"components":{"tsrs":{$entries}}}""",
        )
    }

    private fun artifact(versionRoot: Path): Path {
        Files.createDirectories(versionRoot)
        Files.writeString(versionRoot.resolve("tsrs"), "tsrs-binary")
        Files.writeString(versionRoot.resolve("lib.d.ts"), "lib")
        Files.writeString(versionRoot.resolve("lib.es5.d.ts"), "es5")
        return versionRoot
    }
}
