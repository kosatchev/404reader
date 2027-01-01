import java.io.File
import java.util.Locale
import java.util.Properties
import org.gradle.api.tasks.testing.Test
import com.android.build.api.attributes.BuildTypeAttr
import com.android.build.api.artifact.SingleArtifact
import groovy.json.JsonOutput

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

val unsignedRelease = providers.gradleProperty("unsignedRelease").getOrElse("false").toBooleanStrict()
val releaseSigning = Properties()
val secretDirectory = providers.environmentVariable("READER_SECRETS_DIR").getOrElse(
    File(providers.environmentVariable("DEV_SECRETS_HOME").getOrElse(
        File(System.getProperty("user.home"), "dev-secrets").path), "404reader").path)
val signingInputs = rootProject.file(providers.environmentVariable("READER_SIGNING_PROPERTIES")
    .getOrElse(File(secretDirectory, "signing.properties").path))
if (!unsignedRelease) {
    if (signingInputs.isFile) signingInputs.inputStream().use { releaseSigning.load(it) }
    listOf("storePassword", "keyPassword", "keyAlias").forEach { name ->
        providers.environmentVariable("READER_SIGNING_" + name.uppercase(Locale.ROOT)).orNull
            ?.let { releaseSigning.setProperty(name, it) }
    }
}

android {
    namespace = "app.reader404"
    compileSdk = providers.gradleProperty("app.compileSdk").get().toInt()
    compileSdkMinor = providers.gradleProperty("app.compileSdkMinor").get().toInt()
    buildToolsVersion = "36.0.0"
    ndkVersion = "28.2.13676358"
    buildFeatures { resValues = true; compose = true }
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
    defaultConfig {
        applicationId = providers.gradleProperty("app.applicationId").get()
        minSdk = providers.gradleProperty("app.minSdk").get().toInt()
        targetSdk = providers.gradleProperty("app.targetSdk").get().toInt()
        versionCode = providers.gradleProperty("app.versionCode").get().toInt()
        versionName = providers.gradleProperty("app.versionName").get()
        resValue("string", "app_version", "$versionName ($versionCode)")
        resValue("string", "app_display_name", "404reader")
        testInstrumentationRunner = "app.reader404.AcceptanceRunner"
    }
    sourceSets {
        getByName("main") {
            jniLibs.directories += listOf("mobi", "djvu", "images").map { group ->
                layout.buildDirectory.dir("generated/$group/jniLibs").get().asFile.path
            }
            java.directories += listOf(
                "../third_party/jchmlib/src", "../third_party/rtfparserkit/src",
                "../third_party/rars-java/src", "../third_party/zim-java/src",
            )
        }
        getByName("debug") { assets.directories += "../testdata" }
        getByName("test") { java.directories += "src/sharedTest/java" }
        getByName("androidTest") {
            java.directories += "src/sharedTest/java"
            assets.directories += "../third_party/rars-java/testdata"
        }
    }
    signingConfigs {
        create("local") {
            storeFile = rootProject.file(providers.environmentVariable("READER_SIGNING_STOREFILE").getOrElse(File(secretDirectory, "404reader.p12").path))
            storePassword = releaseSigning.getProperty("storePassword")
            keyPassword = releaseSigning.getProperty("keyPassword")
            keyAlias = releaseSigning.getProperty("keyAlias")
        }
    }
    buildTypes {
        getByName("debug") {
            if (releaseSigning.getProperty("storePassword") != null) {
                signingConfig = signingConfigs.getByName("local")
            }
            if (providers.gradleProperty("isolatedDeviceTest").getOrElse("false").toBoolean()) {
                applicationIdSuffix = ".qa"
                resValue("string", "app_display_name", "404reader QA")
            }
        }
        getByName("release") {
            if (!unsignedRelease) {
                signingConfig = signingConfigs.getByName("local")
            }
            isMinifyEnabled = false
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    testOptions { unitTests.isIncludeAndroidResources = true }
    lint { abortOnError = true; checkReleaseBuilds = true }
    packaging.resources {
        merges += setOf("META-INF/LICENSE", "META-INF/NOTICE", "META-INF/LICENSE.txt", "META-INF/NOTICE.txt", "META-INF/DEPENDENCIES")
        excludes += "META-INF/versions/**"
    }
}

dependencies {
    val composeBom = platform(libs.androidx.compose.bom)
    implementation(composeBom)
    testImplementation(composeBom)
    androidTestImplementation(composeBom)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    implementation(libs.poi.scratchpad) { exclude(group = "org.apache.commons", module = "commons-math3") }
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.vectordrawable.animated)
    implementation(libs.avif.coder) { attributes { attribute(BuildTypeAttr.ATTRIBUTE, objects.named(BuildTypeAttr::class.java, "release")) } }
    implementation(libs.androidsvg)
    implementation(libs.animation.gif)
    implementation(libs.animation.awebp)
    implementation(libs.animation.apng)
    implementation(libs.jsoup)
    implementation(libs.commonmark)
    implementation(libs.commonmark.footnotes)
    implementation(libs.commonmark.tables)
    implementation(libs.commonmark.strikethrough)
    implementation(libs.commonmark.task.list)
    implementation(libs.commonmark.autolink)
    implementation(libs.pdfiumandroid)
    implementation(libs.coroutines.android)
    implementation(libs.tesseract4android)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)

    // Keep transitive version floors without pulling in modules after their parent is removed.
    constraints {
        implementation(libs.androidx.core.ktx)
        implementation(libs.androidx.appcompat)
        implementation(libs.androidx.navigationevent.compose)
        implementation(libs.androidx.annotation.experimental)
        implementation(libs.errorprone.annotations)
        testImplementation(libs.androidx.test.junit)
        testImplementation(libs.androidx.tracing)
    }
}

val checkRarKernel = tasks.register<Exec>("checkRarKernel") {
    group = "verification"
    description = "Verify the independent Java RAR kernel on a bounded JVM."
    val report = layout.buildDirectory.dir("reports/rar-kernel")
    inputs.files(rootProject.fileTree("third_party/rars-java") {
        include("src/**/*.java", "test/**/*.java", "testdata/**")
    }, rootProject.fileTree("testdata/comics"), rootProject.file("tools/checks/check_rars_java.py"))
    inputs.property("readerVersion", providers.gradleProperty("app.versionName"))
    inputs.property("javaVersion", System.getProperty("java.version"))
    outputs.dir(report)
    workingDir(rootProject.projectDir)
    doFirst {
        check(!report.get().asFile.exists() || report.get().asFile.deleteRecursively()) { "Cannot replace generated RAR check output" }
        environment("JAVA_HOME", System.getProperty("java.home"))
        commandLine("python3", rootProject.file("tools/checks/check_rars_java.py"), "--output-dir", report.get().asFile)
    }
}

val checkZimKernel = tasks.register<Exec>("checkZimKernel") {
    group = "verification"
    description = "Verify the independent Java ZIM reader and its source attribution."
    val report = layout.buildDirectory.dir("reports/zim-kernel")
    val runner = rootProject.file("tools/checks/check_zim_java.py")
    inputs.files(rootProject.fileTree("third_party/zim-java"), file("src/main/assets/NOTICE_ZIM.txt"),
        file("src/sharedTest/java/app/reader404/fixtures/GlassFixture.java"), runner)
    inputs.property("javaVersion", System.getProperty("java.version"))
    outputs.dir(report)
    workingDir(rootProject.projectDir)
    environment("JAVA_HOME", System.getProperty("java.home"))
    commandLine("python3", runner, "--output-dir", report.get().asFile)
}

tasks.withType<Test>().configureEach {
    dependsOn(checkRarKernel, checkZimKernel)
    maxHeapSize = "512m"
    jvmArgs("-XX:+UseSerialGC", "-XX:ActiveProcessorCount=2")
    maxParallelForks = 1
    forkEvery = providers.gradleProperty("testForkEvery").getOrElse("1").toLong()
    doFirst {
        val runtime = tasks.named("bundleDebugClassesToRuntimeJar").get().outputs.files.files.firstOrNull { it.name.endsWith(".jar") }
        check(runtime?.isFile == true) { "Application runtime JAR is required for isolation checks" }
        systemProperty("reader404.appClasses", requireNotNull(runtime).absolutePath)
        systemProperty("reader404.wordClasspath", configurations.getByName("debugRuntimeClasspath").files.filter { it.name.endsWith(".jar") }.joinToString(File.pathSeparator) { it.absolutePath })
    }
}
tasks.register("writeRuntimeDependencies") {
    doLast {
        val report = layout.buildDirectory.file("reports/runtime-dependencies.txt").get().asFile
        report.parentFile.mkdirs()
        report.writeText(configurations.getByName("releaseRuntimeClasspath").incoming.resolutionResult.allComponents.mapNotNull { it.moduleVersion?.toString() }.sorted().joinToString("\n", postfix = "\n"))
    }
}

val mobiNative = tasks.register<Exec>("buildMobiNative") {
    inputs.files(rootProject.fileTree("third_party/libmobi/src"), fileTree("src/main/cpp"), rootProject.file("tools/native/build_mobi_native.py"), rootProject.file("tools/lib/android_environment.py"))
    outputs.dir(layout.buildDirectory.dir("generated/mobi/jniLibs"))
    doFirst { commandLine("python3", rootProject.file("tools/native/build_mobi_native.py"), "--sdk", androidComponents.sdkComponents.sdkDirectory.get().asFile) }
}

val djvuNative = tasks.register<Exec>("buildDjvuNative") {
    inputs.files(rootProject.fileTree("third_party/djvudec"), fileTree("src/main/cpp/djvu"), rootProject.file("tools/native/build_djvu_native.py"), rootProject.file("tools/lib/android_environment.py"))
    outputs.dir(layout.buildDirectory.dir("generated/djvu/jniLibs"))
    doFirst { commandLine("python3", rootProject.file("tools/native/build_djvu_native.py"), "--sdk", androidComponents.sdkComponents.sdkDirectory.get().asFile) }
}

val imagesNative = tasks.register<Exec>("buildImagesNative") {
    inputs.files(rootProject.fileTree("third_party/libtiff"), rootProject.fileTree("third_party/libjpeg-turbo"), fileTree("src/main/cpp/images"), rootProject.file("tools/native/build_images_native.py"), rootProject.file("tools/lib/android_environment.py"))
    outputs.dir(layout.buildDirectory.dir("generated/images/jniLibs"))
    doFirst { commandLine("python3", rootProject.file("tools/native/build_images_native.py"), "--sdk", androidComponents.sdkComponents.sdkDirectory.get().asFile) }
}
tasks.named("preBuild").configure { dependsOn(mobiNative, djvuNative, imagesNative) }


// Public build information and APK exports. Keep this block local and editable.
val publicCatalog = extensions.getByType<org.gradle.api.artifacts.VersionCatalogsExtension>().named("libs")
val appSlug = providers.gradleProperty("app.slug").get()
val appVersion = providers.gradleProperty("app.versionName").get()
val artifactsDirectory = providers.gradleProperty("app.artifactsDir").getOrElse("artifacts")
val modulePath = path
val buildInformation = mutableListOf<() -> Map<String, Any?>>()
val exportGroups = listOf("debug", "release").associateWith { mode ->
    tasks.register("export${mode.replaceFirstChar { it.uppercase() }}") {
        group = "distribution"
        description = "Build and export all $mode APK variants."
    }
}

androidComponents.onVariants { variant ->
    val mode = requireNotNull(variant.buildType)
    val title = variant.name.replaceFirstChar { it.uppercase() }
    val flavor = variant.productFlavors.joinToString("-") { it.second }
    val suffix = providers.gradleProperty("app.${mode}FileSuffix").getOrElse("")
    val stem = listOf(appSlug, appVersion, flavor, if (mode == "debug") "debug" else "", suffix)
        .filter { it.isNotEmpty() }.joinToString("-")
    val apkDirectory = variant.artifacts.get(SingleArtifact.APK)
    val minified = android.buildTypes.getByName(mode).isMinifyEnabled
    val mapping = if (minified) variant.artifacts.get(SingleArtifact.OBFUSCATION_MAPPING_FILE) else null
    val assembleTask = "$modulePath:assemble$title"
    val exportName = if (variant.name == mode) "export${title}Apk" else "export$title"
    val category = providers.provider {
        if (mode == "release") "" else if (variant.applicationId.get().endsWith(".qa")) "qa/" else "debug/"
    }
    val exportDirectory = category.map { "$artifactsDirectory/$it$appVersion" }
    val export = tasks.register<Copy>(exportName) {
        group = "distribution"
        description = "Build and export ${variant.name}."
        dependsOn(assembleTask)
        from(apkDirectory) { include("*.apk"); rename { "$stem.apk" } }
        if (mapping != null) from(mapping) { rename { "$stem-mapping.txt" } }
        into(exportDirectory.map { rootProject.file(it) })
    }
    exportGroups.getValue(mode).configure { dependsOn(export) }
    buildInformation += {
        fun relative(file: java.io.File) = file.relativeTo(rootProject.projectDir).invariantSeparatorsPath
        mapOf(
            "name" to variant.name,
            "buildType" to mode,
            "flavors" to variant.productFlavors.toMap(),
            "applicationId" to variant.applicationId.get(),
            "versionName" to variant.outputs.single().versionName.get(),
            "versionCode" to variant.outputs.single().versionCode.get(),
            "minSdk" to variant.minSdk.apiLevel,
            "assembleTask" to assembleTask,
            "exportTask" to "$modulePath:export$title",
            "compileTasks" to listOf("compile${title}Kotlin", "compile${title}JavaWithJavac")
                .filter { tasks.findByName(it) != null }.map { "$modulePath:$it" },
            "unitTestTask" to "test${title}UnitTest".takeIf { tasks.findByName(it) != null }?.let { "$modulePath:$it" },
            "androidTestTask" to "assemble${title}AndroidTest".takeIf { tasks.findByName(it) != null }?.let { "$modulePath:$it" },
            "lintTask" to "$modulePath:lint$title",
            "minifyTask" to "minify${title}WithR8".takeIf { minified }?.let { "$modulePath:$it" },
            "apkDirectory" to relative(apkDirectory.get().asFile),
            "mappingFile" to mapping?.let { relative(it.get().asFile) },
            "artifactStem" to stem,
            "artifactDirectory" to exportDirectory.get()
        )
    }
}

tasks.register("writeBuildInfo") {
    group = "help"
    description = "Write public identity, SDK and actual Android variants to build-info.json."
    val destination = layout.buildDirectory.file("reports/build-info.json")
    outputs.file(destination)
    outputs.upToDateWhen { false }
    doLast {
        val payload = mapOf(
            "schema" to 1,
            "slug" to appSlug,
            "versionName" to android.defaultConfig.versionName,
            "versionCode" to android.defaultConfig.versionCode,
            "applicationId" to android.defaultConfig.applicationId,
            "namespace" to android.namespace,
            "sdk" to mapOf(
                "compile" to "${android.compileSdk}.${android.compileSdkMinor ?: 0}",
                "min" to android.defaultConfig.minSdk,
                "target" to android.defaultConfig.targetSdk,
                "buildTools" to android.buildToolsVersion,
                "ndk" to android.ndkVersion,
                "cmake" to android.externalNativeBuild.cmake.version,
                "jvmTarget" to android.compileOptions.targetCompatibility.toString()
            ),
            "tools" to mapOf("gradle" to gradle.gradleVersion,
                "agp" to publicCatalog.findVersion("androidGradlePlugin").get().requiredVersion,
                "kotlin" to publicCatalog.findVersion("kotlin").get().requiredVersion),
            "runtimeDependenciesTask" to "writeRuntimeDependencies".takeIf { tasks.findByName(it) != null }?.let { "$modulePath:$it" },
            "variants" to buildInformation.map { it() }.sortedBy { it["name"].toString() }
        )
        val file = destination.get().asFile
        file.parentFile.mkdirs()
        file.writeText(JsonOutput.prettyPrint(JsonOutput.toJson(payload)) + "\n")
        println("Build information: ${file.relativeTo(rootProject.projectDir)}")
    }
}
