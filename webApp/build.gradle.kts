plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.kotlinSerialization)
}

kotlin {
    @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
    wasmJs {
        outputModuleName = "composeApp"
        browser {
            commonWebpackConfig {
                outputFileName = "composeApp.js"
            }
        }
        binaries.executable()
    }

    sourceSets {
        wasmJsMain.dependencies {
            implementation(project(":shared"))
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.material3)
            implementation(libs.compose.ui)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.browser)
        }
    }
}

// Workaround for JetBrains CMP-10986 / WebKit Bug #329421:
// Strict-mode JS tail calls into Wasm exports pass NaN for float/double args on Safari/iOS WebKit JIT.
// Wrap Skiko's lazy export wrappers in try/catch so JavaScriptCore cannot optimize them as tail calls.
val skikoMjsFile = layout.buildDirectory.file("compose/skiko-wasmJs-runtime/skiko.mjs")
val skikoTailCallRegex = Regex("""(?m)^export let ([A-Za-z0-9_${'$'}]+) = \(\.\.\.a\) => \(\1 = loadedWasm\._\["\1"\]\)\(\.\.\.a\)\r?$""")

tasks.matching { it.name == "unpackSkikoRuntimeForWasmJs" }.configureEach {
    inputs.property("safariTailCallFixVersion", 1)
    doLast {
        val file = skikoMjsFile.get().asFile
        if (!file.exists()) {
            error("Expected skiko.mjs at ${file.absolutePath}")
        }
        var patchedCount = 0
        val patched = skikoTailCallRegex.replace(file.readText(Charsets.UTF_8)) { match ->
            patchedCount++
            val fnName = match.groupValues[1]
            "export let $fnName = (...a) => { try { return ($fnName = loadedWasm._[\"$fnName\"])(...a); } catch (e) { globalThis.__skikoErr = e; throw e; } }"
        }
        require(patchedCount > 0) {
            "No Skiko tail-call wrappers matched in ${file.absolutePath}; check Skiko wrapper syntax."
        }
        file.writeText(patched, Charsets.UTF_8)
        logger.lifecycle("Patched $patchedCount Skiko tail-call wrappers in ${file.name} for Safari/iOS WebKit compatibility")
    }
}
