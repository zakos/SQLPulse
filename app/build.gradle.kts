// Imported rather than written out: in a Kotlin build script "java" is Gradle's own extension, so
// java.security.KeyStore does not resolve.
import java.io.FileInputStream
import java.security.KeyStore

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    alias(libs.plugins.paparazzi)
}

/**
 * Version code from the CI run number, so each artifact can install over the previous one; a local
 * build falls back to 1. VERSION_CODE overrides both. Read from the environment rather than from
 * git, because starting a process at configuration time would break the configuration cache.
 */
val buildNumber = (System.getenv("VERSION_CODE") ?: System.getenv("GITHUB_RUN_NUMBER"))
    ?.toIntOrNull() ?: 1

/**
 * The version people see. CI publishes a stable GitHub release `v<appVersion>` the first time a
 * pull request that changes this number is merged into main; every other merge only refreshes the
 * rolling "nightly" pre-release. Keep it a plain string on one line: the workflow reads it with sed.
 */
val appVersion = "0.3.0"

/**
 * Signing material, taken from the environment.
 *
 * CI decodes the keystore from a repository secret into a temporary file and passes these four
 * variables; locally you can export the same four. Nothing signing-related is committed, so
 * repository access alone does not let anyone build an update for an installed app.
 *
 * With the variables unset the build falls back to the Android SDK's own debug key, which differs
 * per machine: fine for running on your own device, useless for distributing.
 */
val signingKeystorePath: String? = System.getenv("SIGNING_KEYSTORE_PATH")?.takeIf { it.isNotBlank() }
val signingKeystorePassword: String? = System.getenv("SIGNING_KEYSTORE_PASSWORD")
    ?.takeIf { it.isNotBlank() }

/**
 * A PKCS#12 keystore protects its key with the store password, and an unset secret arrives as an
 * empty string rather than as nothing — hence the blank check, without which the key is opened
 * with no password at all and the build fails on a padding error.
 */
val signingKeyPassword: String? = System.getenv("SIGNING_KEY_PASSWORD")?.takeIf { it.isNotBlank() }
    ?: signingKeystorePassword

/**
 * A PKCS#12 keystore (`.p12`, `.pfx`) can be produced without a JDK — Windows PowerShell exports
 * one — so both formats are accepted, chosen by the file's extension.
 */
val signingStoreType: String? = signingKeystorePath
    ?.substringAfterLast('.', "")
    ?.lowercase()
    ?.let { if (it == "p12" || it == "pfx") "PKCS12" else null }

/**
 * The alias to sign with.
 *
 * SIGNING_KEY_ALIAS names it, but a keystore exported by a tool that does not ask for an alias
 * ends up with one nobody chose. When the variable is unset, the only alias in the keystore is
 * used, which is the whole content of a keystore made for this one purpose.
 */
val signingKeyAlias: String? = System.getenv("SIGNING_KEY_ALIAS")?.takeIf { it.isNotBlank() }
    ?: signingKeystorePath?.let { path ->
        runCatching {
            val store = KeyStore.getInstance(signingStoreType ?: "JKS")
            FileInputStream(path).use { store.load(it, signingKeystorePassword?.toCharArray()) }
            store.aliases().toList().singleOrNull()
        }.getOrNull()
    }

val hasExternalSigning = signingKeystorePath != null &&
    signingKeystorePassword != null &&
    signingKeyAlias != null &&
    signingKeyPassword != null

/**
 * The SQLite JDBC driver's Android natives, which its jar keeps under
 * `org/sqlite/native/Linux-Android/<arch>/` where Android expects `lib/<abi>/`. Unpacked into a
 * generated jniLibs directory rather than committed, so a version bump in the catalog is the whole
 * upgrade. A task class with injected services rather than a Sync with closures, so it stays
 * compatible with the configuration cache CI runs with.
 */
abstract class UnpackSqliteNatives : DefaultTask() {
    @get:InputFiles
    abstract val archives: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @get:Inject
    abstract val archiveOps: ArchiveOperations

    @get:Inject
    abstract val fileOps: FileSystemOperations

    @TaskAction
    fun unpack() {
        val abis = mapOf("aarch64" to "arm64-v8a", "arm" to "armeabi-v7a", "x86" to "x86", "x86_64" to "x86_64")
        val jars = archives.files
        fileOps.sync {
            jars.forEach { from(archiveOps.zipTree(it)) }
            include("org/sqlite/native/Linux-Android/**/*.so")
            eachFile {
                val arch = relativePath.segments.dropLast(1).last()
                relativePath = RelativePath(true, abis.getValue(arch), name)
            }
            includeEmptyDirs = false
            into(outputDir)
        }
    }
}

val sqliteAndroidNatives: Configuration = configurations.create("sqliteAndroidNatives") {
    isCanBeConsumed = false
    isTransitive = false
}

val unpackSqliteNatives = tasks.register<UnpackSqliteNatives>("unpackSqliteNatives") {
    archives.from(sqliteAndroidNatives)
    outputDir.set(layout.buildDirectory.dir("generated/sqliteJniLibs"))
}

/**
 * The Android framework jar Robolectric runs the JVM tests against. Robolectric would otherwise
 * download it itself on the first test, from Maven Central, outside Gradle's cache and outside any
 * repository configuration; resolved here, it is cached and mirrored like every other dependency,
 * and the tests run offline.
 */
val robolectricAndroidAll: Configuration = configurations.create("robolectricAndroidAll") {
    isCanBeConsumed = false
    isTransitive = false
}

/** Points Robolectric at [robolectricAndroidAll]; the jar is an input, its absolute path is not. */
abstract class RobolectricOfflineJars : CommandLineArgumentProvider {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val jars: ConfigurableFileCollection

    override fun asArguments(): List<String> = listOf(
        "-Drobolectric.offline=true",
        "-Drobolectric.dependency.dir=${jars.singleFile.parentFile.absolutePath}",
    )
}

androidComponents {
    onVariants { variant ->
        variant.sources.jniLibs?.addGeneratedSourceDirectory(unpackSqliteNatives, UnpackSqliteNatives::outputDir)
    }
}

android {
    namespace = "hu.laurel.sqlpulse"
    // 37.1: Compose 1.13 (Material3 1.5.0's BOM) asks for the minor SDK release.
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "hu.laurel.sqlpulse"
        minSdk = 28
        targetSdk = 36
        versionCode = buildNumber
        versionName = appVersion

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        /**
         * One key for every build, so an artifact can replace an installed app: Android refuses an
         * update whose signature differs from what is installed. Debug and release share it for
         * the same reason — a debug build already installed on a phone has to be replaceable by
         * the release one.
         */
        getByName("debug") {
            if (hasExternalSigning) {
                storeFile = file(signingKeystorePath!!)
                storePassword = signingKeystorePassword
                storeType = signingStoreType
                keyAlias = signingKeyAlias
                keyPassword = signingKeyPassword
            }
        }
        create("release") {
            if (hasExternalSigning) {
                storeFile = file(signingKeystorePath!!)
                storePassword = signingKeystorePassword
                storeType = signingStoreType
                keyAlias = signingKeyAlias
                keyPassword = signingKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            /**
             * Left unsigned when the secrets are absent, rather than falling back to the debug
             * key: an unsigned release artifact refuses to install and says so, where one signed
             * with a throwaway key installs and then cannot be updated. CI supplies the secrets,
             * so what it publishes is always signed.
             */
            signingConfig = if (hasExternalSigning) signingConfigs.getByName("release") else null
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = false
    }

    androidResources {
        localeFilters += listOf("en", "hu")
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/{AL2.0,LGPL2.1}",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/BC*",
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
                "META-INF/versions/11/OSGI-INF/MANIFEST.MF",
            )
        }
    }

    ksp {
        arg("room.schemaLocation", "$projectDir/schemas")
    }

    testOptions {
        unitTests {
            // Robolectric tests read the app's strings and its merged manifest (the FileProvider).
            isIncludeAndroidResources = true
        }
    }

    lint {
        // Lint reads the app's own sources in full. The test sources are left out: with
        // Paparazzi's layoutlib on the test classpath, lint's Kotlin analysis crashes on them,
        // and nothing under src/test or src/androidTest ships in the APK.
        ignoreTestSources = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        // Hilt's @ApplicationContext and friends on constructor properties: take the Kotlin 2.4
        // default now (parameter and property) rather than a warning per injected class.
        freeCompilerArgs.add("-Xannotation-default-target=param-property")
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.activity.compose)
    implementation(libs.kotlinx.coroutines.android)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)
    implementation(libs.androidx.navigation.compose)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.hilt.android)
    implementation(libs.hilt.navigation.compose)
    ksp(libs.hilt.compiler)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.sqlite)
    implementation(libs.sqlcipher.android)

    implementation(libs.androidx.biometric)
    implementation(libs.androidx.datastore.preferences)

    implementation(libs.sshj) {
        // Android ships its own (stripped) Bouncy Castle; we pull a full one explicitly.
        exclude(group = "org.bouncycastle")
    }
    // Smaller and more permissively licensed than MySQL Connector/J (§4).
    implementation(libs.mariadb.client) {
        // Pulls in a JDK-only waffle/JNA stack for Windows auth that Android has no use for.
        exclude(group = "com.github.waffle")
        exclude(group = "net.java.dev.jna")
        exclude(group = "org.slf4j")
    }
    // The second driver, used only for servers older than MySQL 5.5.3: the modern one hardcodes
    // utf8mb4, which they do not have. See SqlSession for how the choice is made.
    implementation(libs.mysql.legacy.client)
    // Further engines (docs/tobb-motor-terv.md). Only annotations are left out of pgjdbc; mssql-jdbc
    // declares its Azure/Kerberos stack as optional, so nothing of it arrives.
    implementation(libs.postgresql.client) { exclude(group = "org.checkerframework") }
    implementation(libs.mssql.client)
    // SQLite files, over the same JDBC path as every other engine. The classes come from the jar
    // without natives; the Android .so files are unpacked into jniLibs (UnpackSqliteNatives above),
    // because the default jar carries desktop natives only.
    implementation(variantOf(libs.sqlite.jdbc) { classifier("without-natives") })
    sqliteAndroidNatives(variantOf(libs.sqlite.jdbc) { classifier("natives-android") })
    implementation(libs.bouncycastle.prov)
    implementation(libs.bouncycastle.pkix)
    implementation(libs.eddsa)
    implementation(libs.slf4j.nop)

    testImplementation(libs.junit)
    testImplementation(libs.mockk)
    testImplementation(libs.kotlinx.coroutines.test)
    // A real SQLite engine on the JVM, so the schema migrations can be executed in the ordinary
    // check run rather than only on a device. See MigrationSqlTest.
    testImplementation(libs.sqlite.jdbc)
    // A real Context, Room and resources on the JVM for the repositories and DAOs.
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    robolectricAndroidAll(libs.robolectric.android.all)
    // Compose UI interaction tests on the JVM (ui/flows): Robolectric hosts the composition, the
    // screens are driven through their controller interfaces with fakes that record each call.
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    // An SSH server in the test JVM for the tunnel, the host-key pinning and the auth methods.
    testImplementation(libs.sshd.core)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    // Compose UI tests run on a device (instrumentation.yml), never in the ordinary check run.
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    // The empty activity createComposeRule hosts its content in. It belongs to the debug variant
    // rather than to the test, because the manifest it contributes has to be merged into the app
    // under test.
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

// A failing test should say why in the log, not only where.
//
// Gradle's default prints the exception's class and the line it came from, which for an
// integration test against a real server is the least useful half of the answer: "SQLException at
// line 45" could be a refused login, a missing grant or a protocol the driver will not speak, and
// those have nothing to do with each other. CI is the only place these tests ever run, so the
// message and its causes have to be in the log or they are lost.
// Robolectric's native SQLite and Paparazzi's layoutlib cannot share a test JVM (each brings its own
// libandroid_runtime), so the few tests that need the native SQLite run in a task of their own.
// testDebugUnitTest depends on it, so CI and recordPaparazziDebug still run them.
val nativeSqliteCategory = "hu.laurel.sqlpulse.testing.NativeSqlite"
val nativeSqliteUnitTest = tasks.register<Test>("testDebugNativeSqliteUnitTest") {
    description = "Runs the Robolectric tests that need the native SQLite, apart from Paparazzi."
    group = "verification"
    val unitTest = tasks.named<Test>("testDebugUnitTest").get()
    testClassesDirs = unitTest.testClassesDirs
    classpath = unitTest.classpath
    javaLauncher.set(unitTest.javaLauncher)
    useJUnit { includeCategories(nativeSqliteCategory) }
}
tasks.matching { it.name == "testDebugUnitTest" }.configureEach {
    (this as Test).useJUnit { excludeCategories(nativeSqliteCategory) }
    dependsOn(nativeSqliteUnitTest)
}

tasks.withType<Test>().configureEach {
    jvmArgumentProviders.add(
        objects.newInstance<RobolectricOfflineJars>().apply { jars.from(robolectricAndroidAll) },
    )
    testLogging {
        events("failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showCauses = true
        showStackTraces = true
    }
}
