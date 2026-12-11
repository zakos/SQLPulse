package hu.laurel.sqlpulse.testing

/**
 * JUnit category for Robolectric tests that need its native SQLite (`@SQLiteMode(NATIVE)`).
 *
 * The native SQLite comes in Robolectric's native runtime, a library that carries its own copy of
 * Android's runtime. Once it is loaded into a test JVM, Paparazzi's layoutlib can no longer load
 * its libandroid_runtime there ("undefined symbol"), and every screenshot test after it fails. So
 * these tests run in a JVM of their own: testDebugUnitTest leaves them out and
 * testDebugNativeSqliteUnitTest runs only them (see app/build.gradle.kts).
 */
interface NativeSqlite
