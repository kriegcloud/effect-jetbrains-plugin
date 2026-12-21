package dev.effect.intellij.binary

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import com.intellij.openapi.util.SystemInfo
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.effect.intellij.settings.EffectApplicationState
import dev.effect.intellij.settings.EffectApplicationStateService
import dev.effect.intellij.settings.EffectBinaryMode
import dev.effect.intellij.settings.EffectProjectSettings
import dev.effect.intellij.settings.EffectProjectSettingsService
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import java.security.MessageDigest
import java.time.Duration
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private const val CURRENT_TSGO_VERSION = "0.74.3"
private const val STABLE_TYPESCRIPT_HEAD = "2bd066d87f5bafd315be9f40889d0a60b9e58e0b"
private const val NEXT_TYPESCRIPT_HEAD = "5237fd46890956e4bb8177a1a05dcd69e4166560"
private const val BETA_TYPESCRIPT_HEAD = "3e9236361fa97a9e6c685f4833ac457ae2d8c50a"
private const val TYPESCRIPT_7_1_2_HEAD = "715a8bf8d11b6ffac48be74167ea8caefa09e7a7"

class EffectBinaryServiceTest : BasePlatformTestCase() {
    private lateinit var server: HttpServer
    private lateinit var serverExecutor: ExecutorService
    private lateinit var tempDir: Path
    private lateinit var platformPackage: String
    private lateinit var binaryName: String
    private lateinit var stableBinaryName: String
    private lateinit var nextBinaryName: String
    private lateinit var originalRegistryBaseUrl: String
    private lateinit var originalApplicationState: EffectApplicationState

    override fun setUp() {
        super.setUp()
        tempDir = Files.createTempDirectory("effect-binary-test")
        resetWorkspacePackages()
        val osName = System.getProperty("os.name").lowercase()
        val archName = System.getProperty("os.arch").lowercase()
        val os = when {
            osName.contains("mac") -> "darwin"
            osName.contains("linux") -> "linux"
            else -> "win32"
        }
        val arch = when {
            archName == "aarch64" || archName == "arm64" -> "arm64"
            archName == "x86_64" || archName == "amd64" -> "x64"
            else -> "arm"
        }
        platformPackage = "@effect/tsgo-$os-$arch"
        binaryName = if (os == "win32") "tsgo.exe" else "tsgo"
        stableBinaryName = if (os == "win32") "tsc.exe" else "tsc"
        nextBinaryName = if (os == "win32") "tsc-next.exe" else "tsc-next"
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        serverExecutor = Executors.newCachedThreadPool()
        server.executor = serverExecutor
        server.start()
        originalRegistryBaseUrl = EffectBinaryService.getInstance().registryBaseUrl
        val applicationStateService = EffectApplicationStateService.getInstance()
        originalApplicationState = applicationStateService.currentState()
        applicationStateService.loadState(originalApplicationState.copy(binaryCacheDirOverride = tempDir.resolve("cache").toString()))
    }

    override fun tearDown() {
        try {
            server.stop(0)
            serverExecutor.shutdownNow()
            EffectBinaryService.getInstance().registryBaseUrl = originalRegistryBaseUrl
            EffectBinaryService.getInstance().requestTimeout = Duration.ofMinutes(2)
            EffectBinaryService.getInstance().downloadTempDirectory = null
            EffectApplicationStateService.getInstance().loadState(originalApplicationState)
            tempDir.toFile().deleteRecursively()
        } finally {
            super.tearDown()
        }
    }

    fun testLatestModeDownloadsManagedBinary() {
        registerLatestEndpoints(CURRENT_TSGO_VERSION)

        val binaryService = EffectBinaryService.getInstance()
        binaryService.registryBaseUrl = "http://127.0.0.1:${server.address.port}"

        project.getService(EffectProjectSettingsService::class.java).updateSettings(
            EffectProjectSettings(binaryMode = EffectBinaryMode.LATEST),
        )

        val resolution = binaryService.ensureAvailable(project)
        assertEquals(EffectBinaryMode.LATEST, resolution.mode)
        assertEquals(CURRENT_TSGO_VERSION, resolution.version)
        assertEquals(platformPackage, resolution.packageName)
        assertTrue(resolution.binaryPath.toString().contains(CURRENT_TSGO_VERSION))
        assertTrue(Files.exists(resolution.binaryPath))
    }

    fun testLatestModeSelectsStableBinaryMatchingWorkspaceTypeScript() {
        writeWorkspacePackage("typescript", "7.0.2", STABLE_TYPESCRIPT_HEAD)
        registerModernLatestEndpoints(CURRENT_TSGO_VERSION)

        val resolution = resolveLatest()

        assertEquals(stableBinaryName, resolution.binaryPath.fileName.toString())
        assertTrue(Files.exists(resolution.binaryPath.resolveSibling("$stableBinaryName.json")))
    }

    fun testLatestModeSelectsNextBinaryMatchingWorkspaceTypeScript() {
        writeWorkspacePackage("typescript", "7.1.0-dev.20261019.1", NEXT_TYPESCRIPT_HEAD)
        registerModernLatestEndpoints(CURRENT_TSGO_VERSION)

        val resolution = resolveLatest()

        assertEquals(nextBinaryName, resolution.binaryPath.fileName.toString())
    }

    fun testLatestModeFallsBackToNativePreviewWhenTypescriptIsNotNative() {
        writeWorkspacePackage("typescript", "6.0.3", "typescript-six-head")
        writeWorkspacePackage("@typescript/native-preview", "7.1.0-dev.20261019.1", NEXT_TYPESCRIPT_HEAD)
        registerModernLatestEndpoints(CURRENT_TSGO_VERSION)

        val resolution = resolveLatest()

        assertEquals(nextBinaryName, resolution.binaryPath.fileName.toString())
    }

    fun testLatestModeSupportsAliasedNativeTypeScriptPackages() {
        writeWorkspaceRootPackage(
            """{"devDependencies":{"custom-native":"npm:typescript@7.0.2"}}""",
        )
        writeWorkspacePackage("custom-native", "7.0.2", STABLE_TYPESCRIPT_HEAD, actualName = "typescript")
        registerModernLatestEndpoints(CURRENT_TSGO_VERSION)

        val resolution = resolveLatest()

        assertEquals(stableBinaryName, resolution.binaryPath.fileName.toString())
    }

    fun testLatestModeSupportsAliasedNativeTypeScriptHoistedAtAncestor() {
        val aliasName = "effect-tsgo-hoisted-native-${System.nanoTime()}"
        val hoistedPackageRoot = requireNotNull(workspaceRoot().parent)
            .resolve("node_modules")
            .resolve(aliasName)
        writeWorkspaceRootPackage(
            """{"devDependencies":{"$aliasName":"npm:typescript@7.0.2"}}""",
        )
        writePackage(hoistedPackageRoot.resolve("package.json"), "typescript", "7.0.2", STABLE_TYPESCRIPT_HEAD)
        registerModernLatestEndpoints(CURRENT_TSGO_VERSION)

        try {
            val resolution = resolveLatest()

            assertEquals(stableBinaryName, resolution.binaryPath.fileName.toString())
        } finally {
            deleteRecursively(hoistedPackageRoot)
        }
    }

    fun testLatestModeRepairsDamagedCachedInstallationOnce() {
        val metadataRequests = AtomicInteger(0)
        val tarballRequests = AtomicInteger(0)
        writeWorkspacePackage("typescript", "7.0.2", STABLE_TYPESCRIPT_HEAD)
        registerModernLatestEndpoints(CURRENT_TSGO_VERSION, metadataRequests, tarballRequests)

        val initial = resolveLatest()
        val marker = requireNotNull(initial.cacheDirectory).resolve(".install-complete")
        assertTrue(Files.exists(marker))
        Files.delete(initial.binaryPath.resolveSibling("$stableBinaryName.json"))

        val repaired = resolveLatest()

        assertEquals(stableBinaryName, repaired.binaryPath.fileName.toString())
        assertTrue(Files.exists(repaired.binaryPath.resolveSibling("$stableBinaryName.json")))
        assertEquals(2, metadataRequests.get())
        assertEquals(2, tarballRequests.get())
    }

    fun testLatestModeSelectsStableBinaryFromUpstreamManifest() {
        writeWorkspacePackage("typescript", "7.0.2", STABLE_TYPESCRIPT_HEAD)
        registerManifestLatestEndpoints(CURRENT_TSGO_VERSION)

        val resolution = resolveLatest()

        assertEquals(stableBinaryName, resolution.binaryPath.fileName.toString())
        assertTrue(Files.exists(resolution.binaryPath.resolveSibling("upstream.json")))
        assertFalse(Files.exists(resolution.binaryPath.resolveSibling("$stableBinaryName.json")))
    }

    fun testLatestModeSelectsNextBinaryFromUpstreamManifest() {
        writeWorkspacePackage("typescript", "7.1.0-dev.20261019.1", NEXT_TYPESCRIPT_HEAD)
        registerManifestLatestEndpoints(CURRENT_TSGO_VERSION)

        val resolution = resolveLatest()

        assertEquals(nextBinaryName, resolution.binaryPath.fileName.toString())
    }

    fun testLatestModeReusesHealthyManifestInstallation() {
        val metadataRequests = AtomicInteger(0)
        val tarballRequests = AtomicInteger(0)
        writeWorkspacePackage("typescript", "7.0.2", STABLE_TYPESCRIPT_HEAD)
        registerManifestLatestEndpoints(CURRENT_TSGO_VERSION, metadataRequests, tarballRequests)

        resolveLatest()
        val again = resolveLatest()

        assertEquals(stableBinaryName, again.binaryPath.fileName.toString())
        assertEquals(1, metadataRequests.get())
        assertEquals(1, tarballRequests.get())
    }

    fun testLatestModeRepairsManifestInstallationWhenManifestDeleted() {
        val metadataRequests = AtomicInteger(0)
        val tarballRequests = AtomicInteger(0)
        writeWorkspacePackage("typescript", "7.0.2", STABLE_TYPESCRIPT_HEAD)
        registerManifestLatestEndpoints(CURRENT_TSGO_VERSION, metadataRequests, tarballRequests)

        val initial = resolveLatest()
        Files.delete(initial.binaryPath.resolveSibling("upstream.json"))

        val repaired = resolveLatest()

        assertEquals(stableBinaryName, repaired.binaryPath.fileName.toString())
        assertTrue(Files.exists(repaired.binaryPath.resolveSibling("upstream.json")))
        assertEquals(2, metadataRequests.get())
        assertEquals(2, tarballRequests.get())
    }

    fun testLatestModeSelectsLatestArtifactBinaryFromComponentsManifest() {
        writeWorkspacePackage("typescript", "7.0.2", STABLE_TYPESCRIPT_HEAD)
        registerComponentsLatestEndpoints(CURRENT_TSGO_VERSION)

        val resolution = resolveLatest()

        assertEquals(
            listOf("artifacts", "typescript", "7.0.2", stableBinaryName),
            packageRelativeSegments(resolution),
        )
    }

    fun testLatestModeKeepsStandardLibraryBesideSelectedCompiler() {
        writeWorkspacePackage("typescript", "7.0.2", STABLE_TYPESCRIPT_HEAD)
        registerComponentsLatestEndpoints(CURRENT_TSGO_VERSION)

        val resolution = resolveLatest()

        assertEquals("latest-lib", Files.readString(resolution.binaryPath.resolveSibling("lib.d.ts")))
    }

    fun testManagedLibrariesAndTsrsAreRepairedAfterDeletionAndTruncation() {
        writeWorkspacePackage("typescript", "7.0.2", STABLE_TYPESCRIPT_HEAD)
        val downloads = AtomicInteger()
        registerComponentsLatestEndpoints(CURRENT_TSGO_VERSION, tarballRequests = downloads, includeBetaAndTsrs = true)
        val initial = resolveLatest()
        val packageRoot = requireNotNull(initial.cacheDirectory).resolve("package")
        val libraries = listOf(
            packageRoot.resolve("lib/lib.d.ts"),
            packageRoot.resolve("artifacts/tsrs/7.1.0-beta.tsrs7/${if (SystemInfo.isWindows) "tsrs.exe" else "tsrs"}"),
            packageRoot.resolve("artifacts/tsrs/7.1.0-beta.tsrs7/lib.d.ts"),
            initial.binaryPath.resolveSibling("lib.d.ts"),
            initial.binaryPath.resolveSibling("lib.es5.d.ts"),
        )
        var expectedDownloads = 1
        libraries.forEach { library ->
            val original = Files.readString(library)
            Files.delete(library)
            resolveLatest()
            assertEquals(original, Files.readString(library))
            assertEquals(++expectedDownloads, downloads.get())
            resolveLatest()
            assertEquals(expectedDownloads, downloads.get())
            Files.writeString(library, "")
            resolveLatest()
            assertEquals(original, Files.readString(library))
            assertEquals(++expectedDownloads, downloads.get())
            resolveLatest()
            assertEquals(expectedDownloads, downloads.get())
        }
    }

    fun testManagedMarkerUpgradeReinstallsOnlyOnce() {
        val downloads = AtomicInteger()
        registerModernLatestEndpoints(CURRENT_TSGO_VERSION, tarballRequests = downloads)
        writeWorkspacePackage("typescript", "7.0.2", STABLE_TYPESCRIPT_HEAD)
        val initial = resolveLatest()
        val markerPath = requireNotNull(initial.cacheDirectory).resolve(".install-complete")
        val marker = ObjectMapper().readTree(Files.readString(markerPath)) as ObjectNode
        marker.remove("schemaVersion")
        Files.writeString(markerPath, marker.toString())
        resolveLatest()
        resolveLatest()
        assertEquals(2, downloads.get())
    }

    fun testManagedTsrsMarkerUpgradeReinstallsOnlyOnce() {
        val downloads = AtomicInteger()
        registerComponentsLatestEndpoints(CURRENT_TSGO_VERSION, tarballRequests = downloads, includeBetaAndTsrs = true)
        writeWorkspacePackage("typescript", "7.0.2", STABLE_TYPESCRIPT_HEAD)
        val initial = resolveLatest()
        val versionRoot = requireNotNull(initial.cacheDirectory)
        val markerPath = versionRoot.resolve(".install-complete")
        val marker = ObjectMapper().readTree(Files.readString(markerPath)) as ObjectNode
        marker.put("schemaVersion", 2)
        val files = marker.path("files") as ObjectNode
        files.properties().map { it.key }.filter { it.startsWith("artifacts/tsrs/") }.forEach(files::remove)
        Files.writeString(markerPath, marker.toString())
        // An old inventory must be migrated even if the entire untracked tsrs tree is already gone.
        versionRoot.resolve("package/artifacts/tsrs").toFile().deleteRecursively()

        resolveLatest()
        resolveLatest()

        assertEquals(2, downloads.get())
        assertEquals(3, ObjectMapper().readTree(Files.readString(markerPath)).path("schemaVersion").asInt())
        assertEquals("tsrs-lib", Files.readString(versionRoot.resolve("package/artifacts/tsrs/7.1.0-beta.tsrs7/lib.d.ts")))
    }

    fun testManagedMetadataHeaderDeadlineReleasesLocks() = checkFailedTransfer("headers")

    fun testManagedArchiveBodyDeadlineReleasesLocksAndCleansTemporaryFiles() = checkFailedTransfer("body")

    fun testManagedTransportAbortCleansTemporaryFiles() = checkFailedTransfer("abort")

    fun testManagedHttpFailureCleansTemporaryFiles() = checkFailedTransfer("status")

    private fun checkFailedTransfer(failure: String) {
        val version = "8.8.7"
        val tarballName = "failure.tgz"
        val tarball = tempDir.resolve(tarballName)
        writeLegacyTarball(tarball)
        val failing = java.util.concurrent.atomic.AtomicBoolean(true)
        val release = CountDownLatch(1)
        server.createContext("/$platformPackage/$version") { exchange ->
            if (failure == "headers" && failing.get()) {
                release.await(10, TimeUnit.SECONDS)
                exchange.close()
            } else {
                respondJson(exchange, metadataJson(version, tarballName, tarball))
            }
        }
        server.createContext("/tarballs/$tarballName") { exchange ->
            val bytes = Files.readAllBytes(tarball)
            if (failing.get() && failure == "status") {
                exchange.sendResponseHeaders(503, -1)
                exchange.close()
            } else {
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { output ->
                    if (failing.get() && failure in listOf("body", "abort")) {
                        output.write(bytes, 0, 1)
                        output.flush()
                        if (failure == "body") release.await(10, TimeUnit.SECONDS)
                    } else {
                        output.write(bytes)
                    }
                }
            }
        }
        val service = EffectBinaryService.getInstance()
        service.registryBaseUrl = "http://127.0.0.1:${server.address.port}"
        service.requestTimeout = Duration.ofMillis(500)
        val downloads = Files.createDirectory(tempDir.resolve("downloads"))
        service.downloadTempDirectory = downloads
        project.getService(EffectProjectSettingsService::class.java).updateSettings(
            EffectProjectSettings(binaryMode = EffectBinaryMode.PINNED, pinnedVersion = version),
        )
        val executor = Executors.newSingleThreadExecutor()
        try {
            val attempt = executor.submit<Throwable?> {
                try {
                    service.ensureAvailable(project)
                    null
                } catch (error: EffectBinaryException) {
                    error
                }
            }
            val error = attempt.get(5, TimeUnit.SECONDS)
            assertNotNull("Expected $failure failure within deadline", error)
            val expectedMessage = when (failure) {
                "headers", "body" -> "Response deadline exceeded"
                "status" -> "HTTP 503"
                else -> "Could not download"
            }
            assertTrue(error.toString(), error!!.message.orEmpty().contains(expectedMessage))
            Files.list(downloads).use { assertEquals(0L, it.count()) }
            failing.set(false)
            release.countDown()
            service.requestTimeout = Duration.ofSeconds(5)
            executor.submit { service.invalidate(project) }.get(5, TimeUnit.SECONDS)
            val resolution = executor.submit<BinaryResolution> { service.ensureAvailable(project) }.get(5, TimeUnit.SECONDS)
            assertTrue(Files.isRegularFile(resolution.binaryPath))
            Files.list(downloads).use { assertEquals(0L, it.count()) }
        } finally {
            release.countDown()
            executor.shutdownNow()
        }
    }

    fun testLatestModeSelectsNextArtifactBinaryFromComponentsManifest() {
        writeWorkspacePackage("typescript", "7.1.0-dev.20261019.1", NEXT_TYPESCRIPT_HEAD)
        registerComponentsLatestEndpoints(CURRENT_TSGO_VERSION)

        val resolution = resolveLatest()

        assertEquals(
            listOf("artifacts", "typescript", "7.1.0-dev.20261019.1", stableBinaryName),
            packageRelativeSegments(resolution),
        )
    }

    fun testLatestModeReusesHealthyComponentsInstallation() {
        val metadataRequests = AtomicInteger(0)
        val tarballRequests = AtomicInteger(0)
        writeWorkspacePackage("typescript", "7.0.2", STABLE_TYPESCRIPT_HEAD)
        registerComponentsLatestEndpoints(CURRENT_TSGO_VERSION, metadataRequests = metadataRequests, tarballRequests = tarballRequests)

        resolveLatest()
        val again = resolveLatest()

        assertEquals(
            listOf("artifacts", "typescript", "7.0.2", stableBinaryName),
            packageRelativeSegments(again),
        )
        assertEquals(1, metadataRequests.get())
        assertEquals(1, tarballRequests.get())
    }

    // Since 0.52.0 the published packages ship the `latest` compiler only as `lib/tsc`, with its
    // `lib.*.d.ts` files beside it, and keep `artifacts/typescript/<version>/` for the other builds.
    fun testLatestModeFallsBackToCompatBinaryWhenLatestArtifactMissing() {
        writeWorkspacePackage("typescript", "7.0.2", STABLE_TYPESCRIPT_HEAD)
        registerComponentsLatestEndpoints(CURRENT_TSGO_VERSION, includeLatestArtifact = false)

        val resolution = resolveLatest()

        assertEquals(listOf("lib", stableBinaryName), packageRelativeSegments(resolution))
        assertEquals("compat-lib", Files.readString(resolution.binaryPath.resolveSibling("lib.d.ts")))
    }

    fun testLatestModeReusesHealthyInstallationWithoutLatestArtifact() {
        val metadataRequests = AtomicInteger(0)
        val tarballRequests = AtomicInteger(0)
        writeWorkspacePackage("typescript", "7.0.2", STABLE_TYPESCRIPT_HEAD)
        registerComponentsLatestEndpoints(
            CURRENT_TSGO_VERSION,
            includeLatestArtifact = false,
            metadataRequests = metadataRequests,
            tarballRequests = tarballRequests,
        )

        resolveLatest()
        val again = resolveLatest()

        assertEquals(listOf("lib", stableBinaryName), packageRelativeSegments(again))
        assertEquals(1, metadataRequests.get())
        assertEquals(1, tarballRequests.get())
    }

    fun testLatestModeSelectsNextArtifactBinaryWithoutLatestArtifact() {
        writeWorkspacePackage("typescript", "7.1.0-dev.20261019.1", NEXT_TYPESCRIPT_HEAD)
        registerComponentsLatestEndpoints(CURRENT_TSGO_VERSION, includeLatestArtifact = false)

        val resolution = resolveLatest()

        assertEquals(
            listOf("artifacts", "typescript", "7.1.0-dev.20261019.1", stableBinaryName),
            packageRelativeSegments(resolution),
        )
    }

    fun testLatestModeSelectsRetainedPreviousStableMinorFromArtifacts() {
        // Since 0.79.0, `latest` is TypeScript 7.1.2 (shipped only as lib/tsc) and the newest release
        // of the previous minor line, 7.0.2, stays untagged under artifacts/typescript/7.0.2/.
        writeWorkspacePackage("typescript", "7.0.2", STABLE_TYPESCRIPT_HEAD)
        registerTwoStableMinorsEndpoints(CURRENT_TSGO_VERSION)

        val resolution = resolveLatest()

        assertEquals(listOf("artifacts", "typescript", "7.0.2", stableBinaryName), packageRelativeSegments(resolution))
        assertEquals("previous-stable-lib", Files.readString(resolution.binaryPath.resolveSibling("lib.d.ts")))
    }

    fun testLatestModeSelectsNewStableMinorFromLibRootWhenPreviousMinorIsRetained() {
        writeWorkspacePackage("typescript", "7.1.2", TYPESCRIPT_7_1_2_HEAD)
        registerTwoStableMinorsEndpoints(CURRENT_TSGO_VERSION)

        val resolution = resolveLatest()

        assertEquals(listOf("lib", stableBinaryName), packageRelativeSegments(resolution))
        assertEquals("latest-lib-root", Files.readString(resolution.binaryPath.resolveSibling("lib.d.ts")))
    }

    fun testLatestModeRepairsComponentsInstallationWhenArtifactDeleted() {
        val metadataRequests = AtomicInteger(0)
        val tarballRequests = AtomicInteger(0)
        writeWorkspacePackage("typescript", "7.1.0-dev.20261019.1", NEXT_TYPESCRIPT_HEAD)
        registerComponentsLatestEndpoints(CURRENT_TSGO_VERSION, metadataRequests = metadataRequests, tarballRequests = tarballRequests)

        val initial = resolveLatest()
        deleteRecursively(initial.binaryPath.parent)

        val repaired = resolveLatest()

        assertTrue(Files.exists(repaired.binaryPath))
        assertEquals(2, metadataRequests.get())
        assertEquals(2, tarballRequests.get())
    }

    fun testLatestModeRejectsComponentsPackageWhenWorkspaceTypeScriptDoesNotMatch() {
        writeWorkspacePackage("typescript", "7.0.2", "unmatched-head")
        registerComponentsLatestEndpoints(CURRENT_TSGO_VERSION)

        try {
            resolveLatest()
            fail("Expected a components package with no matching TypeScript gitHead to be rejected")
        } catch (error: EffectBinaryException) {
            assertTrue(error.message?.contains("unmatched-head") == true)
            assertTrue(error.message?.contains(STABLE_TYPESCRIPT_HEAD) == true)
            assertTrue(error.message?.contains(NEXT_TYPESCRIPT_HEAD) == true)
        }
    }

    fun testLatestModeSelectsBetaArtifactFromManifestWithTsrsComponent() {
        writeWorkspacePackage("typescript", "7.1.0-beta", BETA_TYPESCRIPT_HEAD)
        registerComponentsLatestEndpoints(
            CURRENT_TSGO_VERSION,
            includeLatestArtifact = false,
            schemaVersion = 5,
            includeProviders = true,
            includeBetaAndTsrs = true,
        )

        val resolution = resolveLatest()

        assertEquals(
            listOf("artifacts", "typescript", "7.1.0-beta", stableBinaryName),
            packageRelativeSegments(resolution),
        )
        assertEquals("beta-lib", Files.readString(resolution.binaryPath.resolveSibling("lib.d.ts")))
    }

    fun testLatestModeKeepsStableCompilerWhenManifestHasTsrsComponent() {
        writeWorkspacePackage("typescript", "7.0.2", STABLE_TYPESCRIPT_HEAD)
        registerComponentsLatestEndpoints(
            CURRENT_TSGO_VERSION,
            includeLatestArtifact = false,
            schemaVersion = 5,
            includeProviders = true,
            includeBetaAndTsrs = true,
        )

        val resolution = resolveLatest()

        assertEquals(listOf("lib", stableBinaryName), packageRelativeSegments(resolution))
    }

    fun testLatestModeParsesSchemaFiveComponentProviderShape() {
        val metadataRequests = AtomicInteger(0)
        val tarballRequests = AtomicInteger(0)
        writeWorkspacePackage("typescript", "7.1.0-dev.20261019.1", NEXT_TYPESCRIPT_HEAD)
        registerComponentsLatestEndpoints(
            CURRENT_TSGO_VERSION,
            schemaVersion = 5,
            includeProviders = true,
            metadataRequests = metadataRequests,
            tarballRequests = tarballRequests,
        )

        val resolution = resolveLatest()
        val again = resolveLatest()

        assertEquals(
            listOf("artifacts", "typescript", "7.1.0-dev.20261019.1", stableBinaryName),
            packageRelativeSegments(resolution),
        )
        assertEquals(resolution.binaryPath, again.binaryPath)
        assertEquals(1, metadataRequests.get())
        assertEquals(1, tarballRequests.get())
    }

    fun testLatestModeRejectsUnsupportedManifestWithoutRedownloading() {
        val metadataRequests = AtomicInteger(0)
        val tarballRequests = AtomicInteger(0)
        registerUnsupportedSchemaLatestEndpoints(CURRENT_TSGO_VERSION, metadataRequests, tarballRequests)

        repeat(2) {
            try {
                resolveLatest()
                fail("Expected a package with an uninterpretable manifest to be rejected")
            } catch (error: EffectBinaryException) {
                assertTrue(error.message?.contains("cannot") == true)
                assertTrue(error.message?.contains("schemaVersion 9") == true)
            }
        }
        assertEquals(1, metadataRequests.get())
        assertEquals(1, tarballRequests.get())
    }

    fun testLatestModeDoesNotUseCompatBinaryForNextComponent() {
        writeWorkspacePackage("typescript", "7.1.0-dev.20261019.1", NEXT_TYPESCRIPT_HEAD)
        registerComponentsLatestEndpoints(CURRENT_TSGO_VERSION, includeNextArtifact = false)

        try {
            resolveLatest()
            fail("Expected the lib/tsc compatibility copy not to stand in for the missing next artifact")
        } catch (error: EffectBinaryException) {
            assertTrue(error.message?.contains(NEXT_TYPESCRIPT_HEAD) == true)
            assertTrue(error.message?.contains(STABLE_TYPESCRIPT_HEAD) == true)
        }
    }

    fun testLatestModeReinstallsWhenMarkerPredatesArtifactTracking() {
        val metadataRequests = AtomicInteger(0)
        val tarballRequests = AtomicInteger(0)
        writeWorkspacePackage("typescript", "7.0.2", STABLE_TYPESCRIPT_HEAD)
        registerComponentsLatestEndpoints(CURRENT_TSGO_VERSION, metadataRequests = metadataRequests, tarballRequests = tarballRequests)

        val initial = resolveLatest()
        stripArtifactKeysFromMarker(requireNotNull(initial.cacheDirectory).resolve(".install-complete"))

        val repaired = resolveLatest()

        assertEquals(
            listOf("artifacts", "typescript", "7.0.2", stableBinaryName),
            packageRelativeSegments(repaired),
        )
        assertEquals(2, metadataRequests.get())
        assertEquals(2, tarballRequests.get())
    }

    fun testLatestModeRejectsManifestPackageWhenWorkspaceTypeScriptDoesNotMatch() {
        writeWorkspacePackage("typescript", "7.0.2", "unmatched-head")
        registerManifestLatestEndpoints(CURRENT_TSGO_VERSION)

        try {
            resolveLatest()
            fail("Expected a manifest package with no matching TypeScript gitHead to be rejected")
        } catch (error: EffectBinaryException) {
            assertTrue(error.message?.contains("unmatched-head") == true)
            assertTrue(error.message?.contains(STABLE_TYPESCRIPT_HEAD) == true)
            assertTrue(error.message?.contains(NEXT_TYPESCRIPT_HEAD) == true)
        }
    }

    fun testLatestModeRejectsModernBinaryWhenWorkspaceTypeScriptDoesNotMatch() {
        val metadataRequests = AtomicInteger(0)
        val tarballRequests = AtomicInteger(0)
        writeWorkspacePackage("typescript", "7.0.2", "unmatched-head")
        registerModernLatestEndpoints(CURRENT_TSGO_VERSION, metadataRequests, tarballRequests)

        repeat(2) {
            try {
                resolveLatest()
                fail("Expected a modern package with no matching TypeScript gitHead to be rejected")
            } catch (error: EffectBinaryException) {
                assertTrue(error.message?.contains("unmatched-head") == true)
                assertTrue(error.message?.contains("$stableBinaryName") == true)
                assertTrue(error.message?.contains("$nextBinaryName") == true)
            }
        }
        assertEquals(1, metadataRequests.get())
        assertEquals(1, tarballRequests.get())
    }

    fun testLatestModeRejectsModernBinaryWhenNoNativeTypeScriptIsInstalled() {
        registerModernLatestEndpoints(CURRENT_TSGO_VERSION)

        try {
            resolveLatest()
            fail("Expected modern binary selection to require a native TypeScript workspace package")
        } catch (error: EffectBinaryException) {
            assertTrue(error.message?.contains("Install typescript >= 7") == true)
        }
    }

    fun testPinnedModeUsesConfiguredVersion() {
        registerPinnedEndpoint("9.9.9")

        val binaryService = EffectBinaryService.getInstance()
        binaryService.registryBaseUrl = "http://127.0.0.1:${server.address.port}"

        project.getService(EffectProjectSettingsService::class.java).updateSettings(
            EffectProjectSettings(
                binaryMode = EffectBinaryMode.PINNED,
                pinnedVersion = "9.9.9",
            ),
        )

        val resolution = binaryService.ensureAvailable(project)
        assertEquals(EffectBinaryMode.PINNED, resolution.mode)
        assertEquals("9.9.9", resolution.version)
        assertTrue(Files.exists(resolution.binaryPath))
    }

    fun testPinnedModeRejectsNonVersionBeforeContactingRegistry() {
        val metadataRequests = AtomicInteger(0)
        writeWorkspacePackage("typescript", "7.0.2", STABLE_TYPESCRIPT_HEAD)
        registerComponentsLatestEndpoints(CURRENT_TSGO_VERSION, metadataRequests = metadataRequests)
        val binaryService = EffectBinaryService.getInstance()
        binaryService.registryBaseUrl = "http://127.0.0.1:${server.address.port}"
        project.getService(EffectProjectSettingsService::class.java).updateSettings(
            EffectProjectSettings(
                binaryMode = EffectBinaryMode.PINNED,
                pinnedVersion = workspaceRoot().resolve("node_modules/@effect/tsgo-linux-x64/lib/tsc").toString(),
            ),
        )

        try {
            binaryService.ensureAvailable(project)
            fail("Expected a pinned path to be rejected")
        } catch (error: EffectBinaryException) {
            assertTrue(error.message, error.message!!.contains("not an exact npm version"))
            assertTrue(error.message, error.message!!.contains("Manual mode"))
        }
        assertEquals(0, metadataRequests.get())
    }

    fun testManagedDownloadRejectsIntegrityMismatch() {
        val version = "8.8.8"
        val tarballName = "${platformPackage.substringAfter('/')}-${version}.tgz"
        val tarballPath = tempDir.resolve(tarballName)
        val cacheRoot = tempDir.resolve("bad-integrity-cache")
        val downloads = Files.createDirectory(tempDir.resolve("integrity-downloads"))
        EffectBinaryService.getInstance().downloadTempDirectory = downloads
        writeLegacyTarball(tarballPath)

        server.createContext("/$platformPackage/$version") { exchange ->
            respondJson(
                exchange,
                """{"dist":{"tarball":"http://127.0.0.1:${server.address.port}/tarballs/$tarballName","integrity":"${badIntegrity()}"}}""",
            )
        }
        server.createContext("/tarballs/$tarballName") { exchange ->
            val bytes = Files.readAllBytes(tarballPath)
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }

        val binaryService = EffectBinaryService.getInstance()
        binaryService.registryBaseUrl = "http://127.0.0.1:${server.address.port}"
        val applicationStateService = EffectApplicationStateService.getInstance()
        val originalApplicationState = applicationStateService.currentState()
        applicationStateService.loadState(originalApplicationState.copy(binaryCacheDirOverride = cacheRoot.toString()))

        project.getService(EffectProjectSettingsService::class.java).updateSettings(
            EffectProjectSettings(
                binaryMode = EffectBinaryMode.PINNED,
                pinnedVersion = version,
            ),
        )

        try {
            binaryService.ensureAvailable(project)
            fail("Expected managed download to reject mismatched npm integrity metadata")
        } catch (error: EffectBinaryException) {
            assertTrue(error.message?.contains("integrity") == true)
        } finally {
            applicationStateService.loadState(originalApplicationState)
        }

        assertFalse(Files.exists(cacheRoot.resolve(version)))
        Files.list(downloads).use { assertEquals(0L, it.count()) }
    }

    fun testManualModeUsesProvidedBinary() {
        val manual = Files.createTempFile(tempDir, "manual", if (binaryName.endsWith(".exe")) ".exe" else "")
        Files.writeString(manual, "manual")
        manual.toFile().setExecutable(true, false)

        project.getService(EffectProjectSettingsService::class.java).updateSettings(
            EffectProjectSettings(
                binaryMode = EffectBinaryMode.MANUAL,
                manualBinaryPath = manual.toString(),
            ),
        )

        val resolution = EffectBinaryService.getInstance().ensureAvailable(project)
        assertEquals(BinarySource.MANUAL, resolution.source)
        assertEquals(manual, resolution.binaryPath)
    }

    fun testManualModeRejectsNonExecutableBinaryWithoutMutatingIt() {
        if (SystemInfo.isWindows) return
        val manual = Files.createTempFile(tempDir, "manual-non-exec", ".tmp")
        Files.writeString(manual, "manual")
        makeNonExecutable(manual)

        project.getService(EffectProjectSettingsService::class.java).updateSettings(
            EffectProjectSettings(
                binaryMode = EffectBinaryMode.MANUAL,
                manualBinaryPath = manual.toString(),
            ),
        )

        try {
            EffectBinaryService.getInstance().ensureAvailable(project)
            fail("Expected manual mode to reject a non-executable binary")
        } catch (error: EffectBinaryException) {
            assertTrue(error.message?.contains("executable") == true)
        }

        assertFalse(Files.isExecutable(manual))
    }

    fun testManualModeRejectsInvalidFilesystemPath() {
        project.getService(EffectProjectSettingsService::class.java).updateSettings(
            EffectProjectSettings(
                binaryMode = EffectBinaryMode.MANUAL,
                manualBinaryPath = "\u0000invalid",
            ),
        )

        try {
            EffectBinaryService.getInstance().ensureAvailable(project)
            fail("Expected manual mode to reject an invalid filesystem path")
        } catch (error: EffectBinaryException) {
            assertTrue(error.message?.contains("valid filesystem path") == true)
        }
    }

    fun testManualModeRejectsRelativePath() {
        project.getService(EffectProjectSettingsService::class.java).updateSettings(
            EffectProjectSettings(
                binaryMode = EffectBinaryMode.MANUAL,
                manualBinaryPath = "relative-tsgo",
            ),
        )

        try {
            EffectBinaryService.getInstance().ensureAvailable(project)
            fail("Expected manual mode to reject a relative binary path")
        } catch (error: EffectBinaryException) {
            assertTrue(error.message?.contains("absolute") == true)
        }
    }

    fun testConcurrentManagedResolutionInstallsIntoCacheOnce() {
        val version = "4.5.6"
        val tarballName = "${platformPackage.substringAfter('/')}-${version}.tgz"
        val tarballPath = tempDir.resolve(tarballName)
        val cacheRoot = tempDir.resolve("managed-cache")
        val metadataRequests = AtomicInteger(0)
        val tarballRequests = AtomicInteger(0)
        val startGate = CountDownLatch(1)
        writeLegacyTarball(tarballPath)

        server.createContext("/$platformPackage/$version") { exchange ->
            metadataRequests.incrementAndGet()
            respondJson(
                exchange,
                metadataJson(version, tarballName, tarballPath),
            )
        }
        server.createContext("/tarballs/$tarballName") { exchange ->
            tarballRequests.incrementAndGet()
            Thread.sleep(250)
            val bytes = Files.readAllBytes(tarballPath)
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }

        val binaryService = EffectBinaryService.getInstance()
        binaryService.registryBaseUrl = "http://127.0.0.1:${server.address.port}"
        val applicationStateService = EffectApplicationStateService.getInstance()
        val originalApplicationState = applicationStateService.currentState()
        applicationStateService.loadState(originalApplicationState.copy(binaryCacheDirOverride = cacheRoot.toString()))

        project.getService(EffectProjectSettingsService::class.java).updateSettings(
            EffectProjectSettings(
                binaryMode = EffectBinaryMode.PINNED,
                pinnedVersion = version,
            ),
        )

        val executor = Executors.newFixedThreadPool(2)
        try {
            val first = executor.submit<BinaryResolution> {
                startGate.await(5, TimeUnit.SECONDS)
                binaryService.ensureAvailable(project)
            }
            val second = executor.submit<BinaryResolution> {
                startGate.await(5, TimeUnit.SECONDS)
                binaryService.ensureAvailable(project)
            }
            startGate.countDown()

            val firstResolution = first.get(10, TimeUnit.SECONDS)
            val secondResolution = second.get(10, TimeUnit.SECONDS)

            assertEquals(firstResolution.binaryPath, secondResolution.binaryPath)
            assertTrue(Files.exists(firstResolution.binaryPath))
            assertEquals(1, metadataRequests.get())
            assertEquals(1, tarballRequests.get())
        } finally {
            executor.shutdownNow()
            applicationStateService.loadState(originalApplicationState)
        }
    }

    fun testConcurrentManagedResolutionDownloadsDistinctVersionsInParallel() {
        val versions = listOf("4.5.7", "4.5.8")
        val cacheRoot = tempDir.resolve("parallel-managed-cache")
        val tarballRequests = AtomicInteger(0)
        val firstDownloadStarted = CountDownLatch(1)
        val bothDownloadsStarted = CountDownLatch(versions.size)
        val releaseDownloads = CountDownLatch(1)

        versions.forEach { version ->
            val tarballName = "${platformPackage.substringAfter('/')}-${version}.tgz"
            val tarballPath = tempDir.resolve(tarballName)
            writeLegacyTarball(tarballPath)
            server.createContext("/$platformPackage/$version") { exchange ->
                respondJson(exchange, metadataJson(version, tarballName, tarballPath))
            }
            server.createContext("/tarballs/$tarballName") { exchange ->
                tarballRequests.incrementAndGet()
                bothDownloadsStarted.countDown()
                if (version == versions.first()) {
                    firstDownloadStarted.countDown()
                }
                releaseDownloads.await(15, TimeUnit.SECONDS)
                val bytes = Files.readAllBytes(tarballPath)
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
        }

        val binaryService = EffectBinaryService.getInstance()
        binaryService.registryBaseUrl = "http://127.0.0.1:${server.address.port}"
        val applicationStateService = EffectApplicationStateService.getInstance()
        val originalApplicationState = applicationStateService.currentState()
        applicationStateService.loadState(originalApplicationState.copy(binaryCacheDirOverride = cacheRoot.toString()))
        project.getService(EffectProjectSettingsService::class.java).updateSettings(
            EffectProjectSettings(binaryMode = EffectBinaryMode.PINNED, pinnedVersion = versions.first()),
        )

        val executor = Executors.newFixedThreadPool(2)
        try {
            val first = executor.submit<BinaryResolution> {
                binaryService.ensureAvailable(project)
            }
            assertTrue("First pinned version did not start downloading", firstDownloadStarted.await(5, TimeUnit.SECONDS))

            project.getService(EffectProjectSettingsService::class.java).updateSettings(
                EffectProjectSettings(binaryMode = EffectBinaryMode.PINNED, pinnedVersion = versions.last()),
            )
            val second = executor.submit<BinaryResolution> {
                binaryService.ensureAvailable(project)
            }

            assertTrue(
                "Downloads for distinct pinned versions should overlap",
                bothDownloadsStarted.await(5, TimeUnit.SECONDS),
            )
            releaseDownloads.countDown()

            val completed = listOf(first, second).map { it.get(10, TimeUnit.SECONDS) }
            assertEquals(versions.toSet(), completed.mapNotNull(BinaryResolution::version).toSet())
            assertEquals(versions.size, tarballRequests.get())
        } finally {
            releaseDownloads.countDown()
            executor.shutdownNow()
            applicationStateService.loadState(originalApplicationState)
        }
    }

    private fun registerLatestEndpoints(version: String) {
        server.createContext("/@effect/tsgo") { exchange ->
            respondJson(exchange, """{"dist-tags":{"latest":"$version"}}""")
        }
        registerPinnedEndpoint(version)
    }

    private fun registerModernLatestEndpoints(
        version: String,
        metadataRequests: AtomicInteger? = null,
        tarballRequests: AtomicInteger? = null,
    ) {
        server.createContext("/@effect/tsgo") { exchange ->
            respondJson(exchange, """{"dist-tags":{"latest":"$version"}}""")
        }
        registerModernPinnedEndpoint(version, metadataRequests, tarballRequests)
    }

    private fun registerManifestLatestEndpoints(
        version: String,
        metadataRequests: AtomicInteger? = null,
        tarballRequests: AtomicInteger? = null,
    ) {
        server.createContext("/@effect/tsgo") { exchange ->
            respondJson(exchange, """{"dist-tags":{"latest":"$version"}}""")
        }
        registerPackageEndpoint(version, ::writeManifestTarball, metadataRequests, tarballRequests)
    }

    private fun registerComponentsLatestEndpoints(
        version: String,
        includeLatestArtifact: Boolean = true,
        includeNextArtifact: Boolean = true,
        schemaVersion: Int = 4,
        includeProviders: Boolean = false,
        includeBetaAndTsrs: Boolean = false,
        metadataRequests: AtomicInteger? = null,
        tarballRequests: AtomicInteger? = null,
    ) {
        server.createContext("/@effect/tsgo") { exchange ->
            respondJson(exchange, """{"dist-tags":{"latest":"$version"}}""")
        }
        registerPackageEndpoint(
            version,
            { path ->
                writeComponentsTarball(path, includeLatestArtifact, includeNextArtifact, schemaVersion, includeProviders, includeBetaAndTsrs)
            },
            metadataRequests,
            tarballRequests,
        )
    }

    /** Models the published 0.79.0 platform package: two stable TypeScript minors, only one tagged. */
    private fun registerTwoStableMinorsEndpoints(version: String) {
        server.createContext("/@effect/tsgo") { exchange ->
            respondJson(exchange, """{"dist-tags":{"latest":"$version"}}""")
        }
        registerPackageEndpoint(version, { path ->
            writeTarball(
                path,
                mapOf(
                    "package/lib/upstream.json" to
                        """
                        {"schemaVersion":5,
                         "tags":{"typescript":{"latest":"7.1.2","next":"7.1.0-dev.20261019.1"}},
                         "components":{"typescript":{
                           "7.0.2":{"gitHead":"$STABLE_TYPESCRIPT_HEAD","provider":"typescript-go"},
                           "7.1.2":{"gitHead":"$TYPESCRIPT_7_1_2_HEAD","provider":"typescript"},
                           "7.1.0-dev.20261019.1":{"gitHead":"$NEXT_TYPESCRIPT_HEAD","provider":"typescript"}
                         }},
                         "profiles":[]}
                        """.trimIndent(),
                    "package/lib/$stableBinaryName" to "latest-binary",
                    "package/lib/lib.d.ts" to "latest-lib-root",
                    "package/artifacts/typescript/7.0.2/$stableBinaryName" to "previous-stable-binary",
                    "package/artifacts/typescript/7.0.2/lib.d.ts" to "previous-stable-lib",
                    "package/artifacts/typescript/7.1.0-dev.20261019.1/$stableBinaryName" to "next-binary",
                    "package/artifacts/typescript/7.1.0-dev.20261019.1/lib.d.ts" to "next-lib",
                ),
            )
        })
    }

    private fun registerUnsupportedSchemaLatestEndpoints(
        version: String,
        metadataRequests: AtomicInteger? = null,
        tarballRequests: AtomicInteger? = null,
    ) {
        server.createContext("/@effect/tsgo") { exchange ->
            respondJson(exchange, """{"dist-tags":{"latest":"$version"}}""")
        }
        registerPackageEndpoint(version, ::writeUnsupportedSchemaTarball, metadataRequests, tarballRequests)
    }

    private fun registerPinnedEndpoint(version: String) {
        registerPackageEndpoint(version, ::writeLegacyTarball)
    }

    private fun registerModernPinnedEndpoint(
        version: String,
        metadataRequests: AtomicInteger? = null,
        tarballRequests: AtomicInteger? = null,
    ) {
        registerPackageEndpoint(version, ::writeModernTarball, metadataRequests, tarballRequests)
    }

    private fun registerPackageEndpoint(
        version: String,
        writeArchive: (Path) -> Unit,
        metadataRequests: AtomicInteger? = null,
        tarballRequests: AtomicInteger? = null,
    ) {
        val tarballName = "${platformPackage.substringAfter('/')}-${version}.tgz"
        val tarballPath = tempDir.resolve(tarballName)
        writeArchive(tarballPath)

        server.createContext("/$platformPackage/$version") { exchange ->
            metadataRequests?.incrementAndGet()
            respondJson(exchange, metadataJson(version, tarballName, tarballPath))
        }
        server.createContext("/tarballs/$tarballName") { exchange ->
            tarballRequests?.incrementAndGet()
            val bytes = Files.readAllBytes(tarballPath)
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
    }

    private fun writeLegacyTarball(path: Path) {
        writeTarball(path, mapOf("package/lib/$binaryName" to "binary"))
    }

    private fun writeModernTarball(path: Path) {
        writeTarball(
            path,
            mapOf(
                "package/lib/$stableBinaryName" to "stable-binary",
                "package/lib/$stableBinaryName.json" to
                    """{"tsVersion":"7.0.2","tsGitHead":"$STABLE_TYPESCRIPT_HEAD"}""",
                "package/lib/$nextBinaryName" to "next-binary",
                "package/lib/$nextBinaryName.json" to
                    """{"tsVersion":"7.1.0-dev.20261019.1","tsGitHead":"$NEXT_TYPESCRIPT_HEAD"}""",
            ),
        )
    }

    private fun writeManifestTarball(path: Path) {
        writeTarball(
            path,
            mapOf(
                "package/lib/$stableBinaryName" to "stable-binary",
                "package/lib/$nextBinaryName" to "next-binary",
                "package/lib/upstream.json" to
                    """
                    {"schemaVersion":2,"profiles":[
                      {"kind":"ts","name":"next","ts":{"npmVersion":"7.1.0-dev.20261019.1","gitHead":"$NEXT_TYPESCRIPT_HEAD"},"binName":"tsc-next"},
                      {"kind":"ts","name":"latest","ts":{"npmVersion":"7.0.2","gitHead":"$STABLE_TYPESCRIPT_HEAD"},"binName":"tsc"},
                      {"kind":"oxlint","name":"oxlint","ts":{"npmVersion":"7.0.2","gitHead":"$STABLE_TYPESCRIPT_HEAD"},"tsgolint":{"npmVersion":"7.0.2001","gitHead":"tsgolint-head"},"oxlint":{"npmVersion":"1.77.0","gitHead":"oxlint-head"}}
                    ]}
                    """.trimIndent(),
                "package/lib/tsgolint" to "tsgolint-binary",
            ),
        )
    }

    private fun writeComponentsTarball(
        path: Path,
        includeLatestArtifact: Boolean,
        includeNextArtifact: Boolean = true,
        schemaVersion: Int = 4,
        includeProviders: Boolean = false,
        includeBetaAndTsrs: Boolean = false,
    ) {
        val latestProvider = if (includeProviders) ",\"provider\":\"typescript-go\"" else ""
        val nextProvider = if (includeProviders) ",\"provider\":\"typescript\"" else ""
        // Since 0.67.0 the manifest adds a `beta` TypeScript tag and a `tsrs` component (a Rust port
        // of the compiler pinned to the beta's git head) under `artifacts/tsrs/<version>/tsrs`.
        val betaTag = if (includeBetaAndTsrs) ",\"beta\":\"7.1.0-beta\"" else ""
        val tsrsTag = if (includeBetaAndTsrs) ",\"tsrs\":{\"latest\":\"7.1.0-beta.tsrs7\"}" else ""
        val betaComponent = if (includeBetaAndTsrs) {
            "\n\"7.1.0-beta\":{\"gitHead\":\"$BETA_TYPESCRIPT_HEAD\"$nextProvider},"
        } else {
            ""
        }
        val tsrsComponent = if (includeBetaAndTsrs) {
            ",\n\"tsrs\":{\"7.1.0-beta.tsrs7\":{\"gitHead\":\"tsrs-head\"," +
                "\"typescript\":{\"version\":\"7.1.0-beta\",\"gitHead\":\"$BETA_TYPESCRIPT_HEAD\"}}}"
        } else {
            ""
        }
        val entries = mutableMapOf(
            "package/lib/upstream.json" to
                """
                {"schemaVersion":$schemaVersion,
                 "tags":{"typescript":{"latest":"7.0.2"$betaTag,"next":"7.1.0-dev.20261019.1"},"oxlint":{"latest":"1.77.0"},"oxlint-tsgolint":{"latest":"7.0.2001"}$tsrsTag},
                 "components":{
                   "typescript":{
                     "7.0.2":{"gitHead":"$STABLE_TYPESCRIPT_HEAD"$latestProvider},$betaComponent
                     "7.1.0-dev.20261019.1":{"gitHead":"$NEXT_TYPESCRIPT_HEAD"$nextProvider}
                   },
                   "oxlint":{"1.77.0":{"gitHead":"oxlint-head"}}$tsrsComponent
                 },
                 "profiles":[{"name":"vite-plus","description":"Vite+ compatibility runtime","dependencies":{"oxlint":"1.77.0"}}]}
                """.trimIndent(),
            "package/lib/$stableBinaryName" to "compat-binary",
            // Since 0.48.0 the compilers no longer embed the standard library; it ships beside each one.
            "package/lib/lib.d.ts" to "compat-lib",
            "package/artifacts/oxlint-tsgolint/7.0.2001/tsgolint" to "tsgolint-binary",
        )
        if (includeLatestArtifact) {
            entries["package/artifacts/typescript/7.0.2/$stableBinaryName"] = "latest-binary"
            entries["package/artifacts/typescript/7.0.2/lib.d.ts"] = "latest-lib"
            entries["package/artifacts/typescript/7.0.2/lib.es5.d.ts"] = "latest-es5-lib"
        }
        if (includeNextArtifact) {
            entries["package/artifacts/typescript/7.1.0-dev.20261019.1/$stableBinaryName"] = "next-binary"
            entries["package/artifacts/typescript/7.1.0-dev.20261019.1/lib.d.ts"] = "next-lib"
        }
        if (includeBetaAndTsrs) {
            entries["package/artifacts/typescript/7.1.0-beta/$stableBinaryName"] = "beta-binary"
            entries["package/artifacts/typescript/7.1.0-beta/lib.d.ts"] = "beta-lib"
            entries["package/artifacts/tsrs/7.1.0-beta.tsrs7/${if (SystemInfo.isWindows) "tsrs.exe" else "tsrs"}"] = "tsrs-binary"
            entries["package/artifacts/tsrs/7.1.0-beta.tsrs7/lib.d.ts"] = "tsrs-lib"
        }
        writeTarball(path, entries)
    }

    private fun writeUnsupportedSchemaTarball(path: Path) {
        writeTarball(
            path,
            mapOf(
                "package/lib/upstream.json" to
                    """{"schemaVersion":9,"binaries":[{"name":"$stableBinaryName","gitHead":"future-head"}]}""",
                "package/lib/$stableBinaryName" to "compat-binary",
            ),
        )
    }

    private fun stripArtifactKeysFromMarker(markerPath: Path) {
        val marker = ObjectMapper().readTree(Files.readString(markerPath))
        val files = marker.path("files") as ObjectNode
        files.properties().map { it.key }.filter { '/' in it }.forEach(files::remove)
        Files.writeString(markerPath, marker.toString())
    }

    private fun packageRelativeSegments(resolution: BinaryResolution): List<String> {
        val packageRoot = requireNotNull(resolution.cacheDirectory).resolve("package")
        return packageRoot.relativize(resolution.binaryPath).map(Path::toString)
    }

    private fun writeTarball(path: Path, entries: Map<String, String>) {
        GzipCompressorOutputStream(Files.newOutputStream(path)).use { gzip ->
            TarArchiveOutputStream(gzip).use { tar ->
                entries.forEach { (entryName, contents) ->
                    val data = contents.toByteArray()
                    val entry = TarArchiveEntry(entryName)
                    entry.size = data.size.toLong()
                    tar.putArchiveEntry(entry)
                    tar.write(data)
                    tar.closeArchiveEntry()
                }
                tar.finish()
            }
        }
    }

    private fun resolveLatest(): BinaryResolution {
        val binaryService = EffectBinaryService.getInstance()
        binaryService.registryBaseUrl = "http://127.0.0.1:${server.address.port}"
        project.getService(EffectProjectSettingsService::class.java).updateSettings(
            EffectProjectSettings(binaryMode = EffectBinaryMode.LATEST),
        )
        return binaryService.ensureAvailable(project)
    }

    private fun writeWorkspaceRootPackage(json: String) {
        val workspaceRoot = workspaceRoot()
        Files.createDirectories(workspaceRoot)
        Files.writeString(workspaceRoot.resolve("package.json"), json)
    }

    private fun writeWorkspacePackage(packageName: String, version: String, gitHead: String, actualName: String = packageName) {
        val workspaceRoot = workspaceRoot()
        val packageJson = workspaceRoot.resolve("node_modules").resolve(packageName).resolve("package.json")
        writePackage(packageJson, actualName, version, gitHead)
    }

    private fun writePackage(packageJson: Path, actualName: String, version: String, gitHead: String) {
        Files.createDirectories(packageJson.parent)
        Files.writeString(
            packageJson,
            """{"name":"$actualName","version":"$version","gitHead":"$gitHead"}""",
        )
    }

    private fun deleteRecursively(root: Path) {
        if (!Files.exists(root)) return
        Files.walk(root).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists) }
    }

    private fun resetWorkspacePackages() {
        val workspaceRoot = workspaceRoot()
        listOf(workspaceRoot.resolve("node_modules"), workspaceRoot.resolve("package.json")).forEach { path ->
            if (!Files.exists(path)) return@forEach
            if (Files.isDirectory(path)) {
                Files.walk(path).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists) }
            } else {
                Files.deleteIfExists(path)
            }
        }
    }

    private fun workspaceRoot(): Path = Path.of(requireNotNull(project.basePath))

    private fun metadataJson(version: String, tarballName: String, tarballPath: Path): String =
        """{"version":"$version","dist":{"tarball":"http://127.0.0.1:${server.address.port}/tarballs/$tarballName","integrity":"${integrity(tarballPath)}"}}"""

    private fun integrity(path: Path): String {
        val digest = MessageDigest.getInstance("SHA-512").digest(Files.readAllBytes(path))
        return "sha512-${Base64.getEncoder().encodeToString(digest)}"
    }

    private fun badIntegrity(): String =
        "sha512-${Base64.getEncoder().encodeToString(ByteArray(64))}"

    private fun respondJson(exchange: HttpExchange, body: String) {
        val bytes = body.toByteArray()
        exchange.responseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(200, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    private fun makeNonExecutable(path: Path) {
        if (System.getProperty("os.name").contains("win", ignoreCase = true)) {
            path.toFile().setExecutable(false, false)
            return
        }

        Files.setPosixFilePermissions(
            path,
            setOf(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.GROUP_READ,
                PosixFilePermission.OTHERS_READ,
            ),
        )
    }
}
