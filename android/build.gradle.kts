import javax.xml.parsers.DocumentBuilderFactory
import org.cyclonedx.gradle.CyclonedxDirectTask
import org.w3c.dom.Element

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.detekt) apply false
    alias(libs.plugins.kover)
    alias(libs.plugins.cyclonedx.bom)
}

dependencies {
    kover(project(":core:rust"))
    kover(project(":core:model"))
    kover(project(":core:data"))
    kover(project(":core:designsystem"))
    kover(project(":engine:documents"))
    kover(project(":engine:ml"))
    kover(project(":app"))
}

kover {
    reports {
        filters {
            excludes {
                classes(
                    "*.BuildConfig",
                    "*.R",
                    "*.R$*",
                    "*\$serializer",
                    "*$\$serializer",
                    "*ComposableSingletons*",
                )
            }
        }
        verify {
            rule("Minimum merged line coverage") {
                minBound(58)
            }
        }
    }
}

allprojects {
    tasks.withType<CyclonedxDirectTask>().configureEach {
        includeConfigs.set(listOf("releaseRuntimeClasspath", "runtimeClasspath"))
    }
}

tasks.register("verifyUiModularity") {
    group = "verification"
    description = "Fails if any Compose/UI Kotlin source file exceeds 600 lines."
    val projectRoot = layout.projectDirectory.asFile
    val uiDirs = listOf(
        layout.projectDirectory.dir("app/src/main/java/app/mbrowser/ui").asFile,
        layout.projectDirectory.dir("core/designsystem/src/main/java/app/mbrowser/ui").asFile,
    )
    doLast {
        val maxLines = 600
        val offenders = mutableListOf<String>()
        for (tree in uiDirs) {
            if (!tree.exists()) continue
            tree.walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .forEach { file ->
                    val count = file.readLines().size
                    if (count > maxLines) {
                        val rel = file.relativeTo(projectRoot).path.replace('\\', '/')
                        offenders += "$rel ($count lines > $maxLines)"
                    }
                }
        }
        if (offenders.isNotEmpty()) {
            throw GradleException(
                "UI modularity check failed for ${offenders.size} file(s):\n" +
                    offenders.joinToString("\n"),
            )
        }
    }
}

tasks.register("verifyCodeModularity") {
    group = "verification"
    description = "Fails if any non-allowlisted production source file across the repository exceeds 600 lines."
    val repoRoot = layout.projectDirectory.asFile.parentFile
    doLast {
        val maxLines = 600
        val scanRoots = listOf(
            "android/core",
            "android/engine",
            "android/app/src/main/java",
            "android/app/src/main/cpp",
            "android/app/src/main/assets/extensions/mbrowser_ext",
            "rust/mbrowser-core/src",
            "rust/mbrowser-plugin-sdk/src",
            "rust/plugins",
            "workers/sync-gateway/src",
            "tools",
        )
        val extensions = setOf("kt", "rs", "js", "mjs", "ts", "cpp", "cc", "h", "hpp", "py")
        val skipDirs = setOf(
            "build",
            "target",
            "node_modules",
            ".cxx",
            "test",
            "tests",
            "androidTest",
            "__pycache__",
        )
        val allowlist = setOf(
            "rust/mbrowser-core/src/russian_g2p/lexicon_data.rs",
            "android/engine/documents/src/main/java/app/mbrowser/engine/book/OfflineWordLexiconData.kt",
        )
        val missingAllowlisted = allowlist.filter { !File(repoRoot, it).isFile }
        if (missingAllowlisted.isNotEmpty()) {
            throw GradleException(
                "Code modularity allowlist contains missing file(s):\n" +
                    missingAllowlisted.joinToString("\n"),
            )
        }
        var scannedCount = 0
        val offenders = mutableListOf<Pair<Int, String>>()
        for (rootRel in scanRoots) {
            val rootDir = File(repoRoot, rootRel)
            if (!rootDir.exists()) continue
            rootDir.walkTopDown()
                .onEnter { dir -> dir.name !in skipDirs }
                .filter { file ->
                    if (!file.isFile) return@filter false
                    val ext = file.extension.lowercase()
                    if (ext !in extensions) return@filter false
                    val name = file.name
                    if (ext == "rs" && (name == "tests.rs" || name.endsWith("_tests.rs"))) return@filter false
                    if (ext == "py" && (name.startsWith("test_") || name.endsWith("_test.py"))) return@filter false
                    true
                }
                .forEach { file ->
                    scannedCount += 1
                    val rel = file.relativeTo(repoRoot).path.replace('\\', '/')
                    if (rel in allowlist) return@forEach
                    val count = file.readLines().size
                    if (count > maxLines) {
                        offenders += count to "$rel ($count lines > $maxLines)"
                    }
                }
        }
        if (scannedCount == 0) {
            throw GradleException("Code modularity check scanned 0 production files under ${repoRoot.path}")
        }
        if (offenders.isNotEmpty()) {
            throw GradleException(
                "Code modularity check failed for ${offenders.size} file(s):\n" +
                    offenders.sortedByDescending { it.first }.joinToString("\n") { it.second },
            )
        }
        logger.lifecycle(
            "verifyCodeModularity: verified $scannedCount production files " +
                "(<= $maxLines lines; ${allowlist.size} allowlisted static lexicon tables)",
        )
    }
}

tasks.register("verifyLocalizationParity") {
    group = "verification"
    description = "Verifies EN (values/) and RU (values-ru/) string/plurals parity, quantities, and format specifiers."
    val projectRoot = layout.projectDirectory.asFile
    doLast {
        val moduleDirs = listOf(
            "core/designsystem",
            "core/data",
            "engine/documents",
            "engine/ml",
            "app",
        )
        val placeholderRegex = Regex("""%(?:([0-9]+)\$)?[-#+ 0,(]*(?:[0-9]+)?(?:\.[0-9]+)?([a-zA-Z])""")
        fun formatSignature(text: String): List<Pair<Int, String>> {
            val cleaned = text.replace("%%", "")
            var nextPos = 1
            return placeholderRegex.findAll(cleaned)
                .filter { it.groupValues[2] != "n" }
                .map { m ->
                    val explicit = m.groupValues[1].toIntOrNull()
                    val pos = explicit ?: nextPos++
                    pos to m.groupValues[2].lowercase()
                }
                .sortedBy { it.first }
                .toList()
        }
        fun parseStringsXml(file: java.io.File): Pair<Map<String, String>, Map<String, Map<String, String>>> {
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
            doc.documentElement.normalize()
            val strings = linkedMapOf<String, String>()
            val plurals = linkedMapOf<String, MutableMap<String, String>>()
            val nodes = doc.documentElement.childNodes
            for (i in 0 until nodes.length) {
                val node = nodes.item(i) as? Element ?: continue
                val name = node.getAttribute("name").trim()
                if (name.isEmpty()) continue
                if (node.getAttribute("translatable").equals("false", ignoreCase = true)) continue
                when (node.tagName) {
                    "string" -> strings[name] = node.textContent
                    "plurals" -> {
                        val qtyMap = linkedMapOf<String, String>()
                        val items = node.getElementsByTagName("item")
                        for (j in 0 until items.length) {
                            val item = items.item(j) as? Element ?: continue
                            qtyMap[item.getAttribute("quantity").trim()] = item.textContent
                        }
                        plurals[name] = qtyMap
                    }
                }
            }
            return strings to plurals
        }
        val errors = mutableListOf<String>()
        for (mod in moduleDirs) {
            val resDir = File(projectRoot, "$mod/src/main/res")
            val enFile = File(resDir, "values/strings.xml")
            val ruFile = File(resDir, "values-ru/strings.xml")
            if (!enFile.exists() && !ruFile.exists()) continue
            if (!enFile.exists()) {
                errors += "[$mod] Missing default values/strings.xml"
                continue
            }
            if (!ruFile.exists()) {
                errors += "[$mod] Missing values-ru/strings.xml"
                continue
            }
            val (enStrings, enPlurals) = parseStringsXml(enFile)
            val (ruStrings, ruPlurals) = parseStringsXml(ruFile)
            val missingInRu = enStrings.keys - ruStrings.keys
            val extraInRu = ruStrings.keys - enStrings.keys
            if (missingInRu.isNotEmpty()) errors += "[$mod] Missing RU strings: $missingInRu"
            if (extraInRu.isNotEmpty()) errors += "[$mod] Extra RU strings: $extraInRu"
            for (k in enStrings.keys.intersect(ruStrings.keys)) {
                val enV = enStrings.getValue(k)
                val ruV = ruStrings.getValue(k)
                if (enV.isBlank() || ruV.isBlank()) errors += "[$mod] Blank translation for <string name=\"$k\">"
                if (formatSignature(enV) != formatSignature(ruV)) {
                    errors += "[$mod] Format specifier mismatch for '$k': EN=${formatSignature(enV)} vs RU=${formatSignature(ruV)}"
                }
            }
            val missingPluralsRu = enPlurals.keys - ruPlurals.keys
            val extraPluralsRu = ruPlurals.keys - enPlurals.keys
            if (missingPluralsRu.isNotEmpty()) errors += "[$mod] Missing RU plurals: $missingPluralsRu"
            if (extraPluralsRu.isNotEmpty()) errors += "[$mod] Extra RU plurals: $extraPluralsRu"
            for (k in enPlurals.keys.intersect(ruPlurals.keys)) {
                val enQ = enPlurals.getValue(k)
                val ruQ = ruPlurals.getValue(k)
                val needEn = setOf("one", "other")
                val needRu = setOf("one", "few", "many", "other")
                if (!enQ.keys.containsAll(needEn)) errors += "[$mod] EN plural '$k' missing quantities ${needEn - enQ.keys}"
                if (!ruQ.keys.containsAll(needRu)) errors += "[$mod] RU plural '$k' missing quantities ${needRu - ruQ.keys}"
                val expectedSig = formatSignature(enQ["other"] ?: enQ.values.firstOrNull().orEmpty())
                (enQ.values + ruQ.values).forEach { v ->
                    if (formatSignature(v) != expectedSig) {
                        errors += "[$mod] Plural format mismatch in '$k': '$v'"
                    }
                }
            }
        }
        if (errors.isNotEmpty()) {
            throw GradleException("Localization parity check failed:\n" + errors.joinToString("\n"))
        }
    }
}
