package info.guardianproject.arti

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ArtiGuardStateRecoveryRobolectricTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val application: Application = mock()

    private val corruptInitLog = """
        ERROR: Failed to initialize Arti: tor: corrupted data in persistent state: Error setting up the guard manager
        Caused by:
          0: Error setting up the guard manager
          1: Problem accessing persistent guard state
          2: JSON error while loading persistent data on state/guards.json
          3: expected value at line 1 column 1
    """.trimIndent()

    @Test
    fun `corrupt guards error quarantines file retries once and restores listener`() {
        val dataDir = temporaryFolder.newFolder("arti-recover")
        val stateDir = dataDir.resolve("state").resolve("state").apply { mkdirs() }
        val guards = stateDir.resolve("guards.json").apply { writeText("") }
        val other = stateDir.resolve("keys").apply { writeText("keep") }

        val receivedLogs = mutableListOf<String?>()
        val originalListener = ArtiLogListener { receivedLogs.add(it) }
        val proxy = ArtiProxy.Builder(application)
            .setLogListener(originalListener)
            .build()

        var activeCallback: ArtiLogListener? = null
        var initAttempts = 0

        val result = proxy.initializeAllowingGuardRecovery(
            dataDir = dataDir,
            setLogCallback = { activeCallback = it },
            initializeNative = {
                initAttempts++
                if (initAttempts == 1) {
                    activeCallback?.onLogLine(corruptInitLog)
                    -3
                } else {
                    activeCallback?.onLogLine("Arti initialized successfully")
                    0
                }
            }
        )

        assertEquals(0, result)
        assertEquals(2, initAttempts)
        assertSame(originalListener, activeCallback)
        assertFalse(guards.exists())
        assertEquals("keep", other.readText())
        assertEquals(listOf(corruptInitLog, "Arti initialized successfully"), receivedLogs)
    }

    @Test
    fun `non corrupt init error does not quarantine or retry and restores listener`() {
        val dataDir = temporaryFolder.newFolder("arti-no-recover")
        val stateDir = dataDir.resolve("state").resolve("state").apply { mkdirs() }
        val guards = stateDir.resolve("guards.json").apply { writeText("{\"valid\":true}") }

        val originalListener = ArtiLogListener {}
        val proxy = ArtiProxy.Builder(application)
            .setLogListener(originalListener)
            .build()

        var activeCallback: ArtiLogListener? = null
        var initAttempts = 0

        val result = proxy.initializeAllowingGuardRecovery(
            dataDir = dataDir,
            setLogCallback = { activeCallback = it },
            initializeNative = {
                initAttempts++
                activeCallback?.onLogLine("ERROR: Failed to initialize Arti: network unreachable")
                -3
            }
        )

        assertEquals(-3, result)
        assertEquals(1, initAttempts)
        assertSame(originalListener, activeCallback)
        assertTrue(guards.isFile)
        assertEquals("{\"valid\":true}", guards.readText())
    }

    @Test
    fun `listener is restored in finally when native init throws`() {
        val dataDir = temporaryFolder.newFolder("arti-throw")
        val originalListener = ArtiLogListener {}
        val proxy = ArtiProxy.Builder(application)
            .setLogListener(originalListener)
            .build()

        var activeCallback: ArtiLogListener? = null

        try {
            proxy.initializeAllowingGuardRecovery(
                dataDir = dataDir,
                setLogCallback = { activeCallback = it },
                initializeNative = { throw IllegalStateException("synthetic crash") }
            )
            fail("Expected exception")
        } catch (e: IllegalStateException) {
            assertEquals("synthetic crash", e.message)
        }

        assertSame(originalListener, activeCallback)
    }

    @Test
    fun `retry failure stops after one retry and does not re-quarantine`() {
        val dataDir = temporaryFolder.newFolder("arti-single-retry")
        val originalListener = ArtiLogListener {}
        val proxy = ArtiProxy.Builder(application)
            .setLogListener(originalListener)
            .build()

        var activeCallback: ArtiLogListener? = null
        var initAttempts = 0
        var quarantineCalls = 0

        val result = proxy.initializeAllowingGuardRecovery(
            dataDir = dataDir,
            setLogCallback = { activeCallback = it },
            initializeNative = {
                initAttempts++
                activeCallback?.onLogLine(corruptInitLog)
                -3
            },
            quarantineGuardsFile = {
                quarantineCalls++
                dataDir.resolve("guards.json.corrupt-1")
            }
        )

        assertEquals(-3, result)
        assertEquals(2, initAttempts)
        assertEquals(1, quarantineCalls)
        assertSame(originalListener, activeCallback)
    }
}
