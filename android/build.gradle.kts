plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.detekt) apply false
    alias(libs.plugins.kover)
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
                minBound(28)
            }
        }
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
