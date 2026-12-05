import org.jetbrains.changelog.Changelog
import org.jetbrains.changelog.markdownToHTML
import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType
import org.jetbrains.intellij.platform.gradle.TestFrameworkType

plugins {
    id("java")
    alias(libs.plugins.kotlin)
    id("org.jetbrains.intellij.platform")
    alias(libs.plugins.changelog)
    alias(libs.plugins.qodana)
    alias(libs.plugins.kover)
}

group = providers.gradleProperty("pluginGroup").get()
version = providers.gradleProperty("pluginVersion").get()

kotlin {
    jvmToolchain(25)
    // The 262 platform supplies Kotlin 2.4 at runtime.
    compilerOptions {
        languageVersion.set(org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_4)
        apiVersion.set(org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_4)
    }
}

dependencies {
    implementation(libs.commonsCompress)
    implementation(libs.jacksonDatabind)
    implementation(libs.javaWebSocket)

    testImplementation(libs.junit)
    testImplementation(libs.opentest4j)

    intellijPlatform {
        webstorm(providers.gradleProperty("platformVersion"))
        bundledPlugins(providers.gradleProperty("platformBundledPlugins").map { value ->
            value.split(',').map(String::trim).filter(String::isNotEmpty)
        })
        plugins(providers.gradleProperty("platformPlugins").map { value ->
            value.split(',').map(String::trim).filter(String::isNotEmpty)
        })
        bundledModules(providers.gradleProperty("platformBundledModules").map { value ->
            value.split(',').map(String::trim).filter(String::isNotEmpty)
        })
        testFramework(TestFrameworkType.Platform)
    }
}

intellijPlatform {
    pluginConfiguration {
        id = providers.gradleProperty("pluginId")
        name = providers.gradleProperty("pluginName")
        version = providers.gradleProperty("pluginVersion")

        description = providers.fileContents(layout.projectDirectory.file("README.md")).asText.map {
            val start = "<!-- Plugin description -->"
            val end = "<!-- Plugin description end -->"

            with(it.lines()) {
                if (!containsAll(listOf(start, end))) {
                    throw GradleException("Plugin description section not found in README.md:\n$start ... $end")
                }

                subList(indexOf(start) + 1, indexOf(end)).joinToString("\n").let(::markdownToHTML)
            }
        }

        val changelog = project.changelog
        changeNotes = providers.gradleProperty("pluginVersion").map { pluginVersion ->
            with(changelog) {
                renderItem(
                    (getOrNull(pluginVersion) ?: getUnreleased())
                        .withHeader(false)
                        .withEmptySections(false),
                    Changelog.OutputType.HTML,
                )
            }
        }

        vendor {
            name = "Effect"
            email = "hello@effect.website"
            url = "https://effect.website"
        }

        ideaVersion {
            sinceBuild = providers.gradleProperty("pluginSinceBuild")
            untilBuild = providers.gradleProperty("pluginUntilBuild")
        }
    }

    signing {
        certificateChain = providers.environmentVariable("CERTIFICATE_CHAIN")
        privateKey = providers.environmentVariable("PRIVATE_KEY")
        password = providers.environmentVariable("PRIVATE_KEY_PASSWORD")
    }

    publishing {
        token = providers.environmentVariable("PUBLISH_TOKEN")
        channels = providers.gradleProperty("pluginVersion").map { pluginVersion ->
            listOf(pluginVersion.substringAfter('-', "").substringBefore('.').ifEmpty { "default" })
        }
    }

    pluginVerification {
        ides {
            create(IntelliJPlatformType.WebStorm, providers.gradleProperty("platformVersion"))
            create(IntelliJPlatformType.WebStorm, providers.gradleProperty("pluginVerifierWebStormVersion"))
            create(IntelliJPlatformType.IntellijIdeaUltimate, providers.gradleProperty("pluginVerifierIntelliJIdeaVersion"))
        }
    }
}

intellijPlatformTesting {
    testIde {
        register("testIdeVerifierWebStorm") {
            type = IntelliJPlatformType.WebStorm
            version = providers.gradleProperty("pluginVerifierWebStormVersion")
            testFramework(TestFrameworkType.Platform)
            plugins {
                bundledPlugins("JavaScript", "NodeJS", "com.intellij.modules.jcef")
            }
            task {
                filter {
                    includeTestsMatching("dev.effect.intellij.lsp.EffectDiagnosticDirectivesTest")
                    includeTestsMatching("dev.effect.intellij.lsp.fixall.*")
                    includeTestsMatching("dev.effect.intellij.lsp.EffectNewSchemaClassGuardTest")
                    includeTestsMatching("dev.effect.intellij.lsp.EffectLspStatusOwnershipTest")
                    includeTestsMatching("dev.effect.intellij.lsp.EffectLspCoreRegressionTest")
                    includeTestsMatching("dev.effect.intellij.lsp.EffectLspStartupBoundaryTest")
                    includeTestsMatching("dev.effect.intellij.settings.EffectTypeScriptSettingsDialogTest")
                    includeTestsMatching("dev.effect.intellij.ui.RuntimeInspectionTest")
                    includeTestsMatching("dev.effect.intellij.lsp.EffectDiagnosticDirectivePlatformCompletionTest")
                    includeTestsMatching("dev.effect.intellij.schema.EffectJsonSchemaProviderTest")
                    includeTestsMatching("dev.effect.intellij.typescript.EffectTsrsTypeScriptTest")
                }
            }
        }
    }
    runIde {
        // Sandbox launch against the newest verified WebStorm line (currently the 2026.3 EAP), so the
        // plugin can be smoked on the upper edge of the compatibility range without replacing the
        // stable compile target.
        register("runIdeVerifierWebStorm") {
            type = IntelliJPlatformType.WebStorm
            version = providers.gradleProperty("pluginVerifierWebStormVersion")
        }
    }
}

changelog {
    groups.empty()
    repositoryUrl = providers.gradleProperty("pluginRepositoryUrl")
    versionPrefix = ""
}

kover {
    reports {
        total {
            xml {
                onCheck = true
            }
        }
    }
}

tasks {
    wrapper {
        gradleVersion = providers.gradleProperty("gradleVersion").get()
    }

    publishPlugin {
        dependsOn(patchChangelog)
    }

    // Ship the license and third-party notices (including Java-WebSocket's MIT notice, which its JAR
    // does not carry) at the root of the plugin directory inside the distribution ZIP.
    prepareSandbox {
        from(layout.projectDirectory.files("LICENSE", "THIRD_PARTY_NOTICES.md")) {
            into(pluginName)
        }
    }
}

// Sandbox IDE boots (runIde, runIdeVerifierWebStorm) may run inside agent sandboxes whose host
// ~/.config is read-only. The platform's desktop probe (`plasmashell --version`, see
// com.intellij.util.ui.UnixDesktopEnv) would then raise a KDE "configuration file not writable"
// dialog against the host Plasma configuration. Give every sandbox IDE its own throwaway XDG config
// home so neither the IDE nor its child processes touch the host configuration.
tasks.withType<org.jetbrains.intellij.platform.gradle.tasks.RunIdeTask>().configureEach {
    val sandboxXdgConfigHome = layout.buildDirectory.dir("sandbox-xdg/config")
    environment("XDG_CONFIG_HOME", sandboxXdgConfigHome.get().asFile.absolutePath)
    doFirst { sandboxXdgConfigHome.get().asFile.mkdirs() }
}

tasks.named<org.jetbrains.qodana.tasks.QodanaScanTask>("qodanaScan") {
    arguments.set(listOf("--fail-threshold", "0"))
    mustRunAfter(tasks.matching { candidate -> candidate.name != name })
}
