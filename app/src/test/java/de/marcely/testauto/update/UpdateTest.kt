package de.marcely.testauto.update

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

class UpdateTest {
    private var latest: () -> AppRelease? = { null }
    private var fetches = 0
    private var now = 0L
    private var checksOnOpen = true
    /** Holds the work back until [work] is run, to act in between. */
    private var later = false
    private val work = ArrayDeque<() -> Unit>()

    private class FakeInstaller : UpdateInstaller {
        var allowed = true
        var downloadError: Exception? = null
        var installError: Exception? = null
        var installs = 0
        var discards = 0
        override fun canInstall() = allowed
        override fun download(release: AppRelease, isCancelled: () -> Boolean, onProgress: (Float) -> Unit): File {
            downloadError?.let { throw it }
            onProgress(0.5f)
            return File("update.apk")
        }

        override fun install(apk: File) {
            installError?.let { throw it }
            installs++
        }

        override fun discard() {
            discards++
        }
    }

    private val installer = FakeInstaller()
    private val newer = AppRelease("999.0", "", "https://example.invalid/app.apk", 1)

    private fun viewModel() = UpdateViewModel(
        currentVersion = "1.0",
        checksOnOpen = { checksOnOpen },
        fetchLatest = { fetches++; latest() },
        installer = installer,
        background = { _, run -> if (later) work += run else run() },
        main = { it() },
        clock = { now },
        log = {},
    )

    @After fun tearDown() {
        UpdateReceiver.listener = null
    }

    private val arm = listOf("arm64-v8a", "armeabi-v7a", "armeabi")

    private fun release(vararg apks: String, body: String = "null") = """{"tag_name":"v1.1","body":$body,"assets":[""" +
        apks.joinToString(",") { """{"name":"$it","size":5,"digest":"sha256:AB12","browser_download_url":"https://x/$it"}""" } + "]}"

    @Test fun comparesVersionsByNumber() {
        assertTrue(UpdateChecker.isNewer("1.10", "1.9"))
        assertTrue(UpdateChecker.isNewer("v1.0.1", "1.0"))
        assertFalse(UpdateChecker.isNewer("1.0.0", "1.0"))
        assertFalse(UpdateChecker.isNewer("0.9", "1.0"))
        assertFalse(UpdateChecker.isNewer("nightly", "1.0"))
    }

    @Test fun parsesGitHubRelease() {
        val body = """"<!-- download -->\r\n## Which file?\r\n| a | b |\r\n<!-- /download -->\r\n\r\n""" +
            """## Changes\r\n* Add thing (abc1234)\r\n\r\n**Full Changelog**: https://x""""
        val release = UpdateChecker.parse(release("mapping.txt", "DriveBy-Auto-v1.1-arm.apk", body = body), arm)!!
        assertEquals("1.1", release.version)
        assertEquals("Changes\n• Add thing", release.notes)
        assertEquals("https://x/DriveBy-Auto-v1.1-arm.apk", release.apkUrl)
        assertEquals("ab12", release.apkSha256)
    }

    @Test fun takesTheApkForThisProcessor() {
        val both = release("DriveBy-Auto-v1.1-x86.apk", "DriveBy-Auto-v1.1-arm.apk")
        fun url(json: String, abis: List<String>) = UpdateChecker.parse(json, abis)?.apkUrl?.substringAfterLast('/')
        assertEquals("DriveBy-Auto-v1.1-arm.apk", url(both, arm))
        assertEquals("DriveBy-Auto-v1.1-arm.apk", url(both, listOf("armeabi-v7a")))
        // An emulator that also translates ARM code.
        val emulator = listOf("x86_64", "arm64-v8a", "x86", "armeabi-v7a")
        assertEquals("DriveBy-Auto-v1.1-x86.apk", url(both, emulator))
        assertEquals("DriveBy-Auto-v1.1-arm.apk", url(release("DriveBy-Auto-v1.1-arm.apk"), emulator))
        // Nothing that would run here.
        assertNull(url(release("DriveBy-Auto-v1.1-x86.apk"), arm))
        assertNull(url(release("DriveBy-Auto-v1.1-arm.apk"), listOf("x86_64", "x86")))
        assertEquals("DriveBy-Auto-v1.1.apk", url(release("DriveBy-Auto-v1.1.apk"), arm))
    }

    @Test fun releaseWithoutApkIsIgnored() = assertNull(UpdateChecker.parse(release(), arm))

    @Test fun automaticCheckStaysSilentWhenItFails() {
        latest = { throw IOException("offline") }
        val updates = viewModel()
        updates.checkOnOpen()
        assertEquals(UpdatePhase.IDLE, updates.state.phase)
        assertFalse(updates.state.isDialogVisible)
    }

    @Test fun automaticCheckStaysSilentWhenUpToDate() {
        val updates = viewModel()
        updates.checkOnOpen()
        assertEquals(UpdatePhase.IDLE, updates.state.phase)
        assertFalse(updates.state.isDialogVisible)
    }

    @Test fun manualCheckReportsTheOutcome() {
        val updates = viewModel()
        updates.checkNow()
        assertEquals(UpdatePhase.UP_TO_DATE, updates.state.phase)
        latest = { throw IOException("offline") }
        updates.checkNow()
        assertEquals(UpdatePhase.CHECK_FAILED, updates.state.phase)
    }

    @Test fun checkAskedForDuringAnAutomaticOneReports() {
        later = true
        val updates = viewModel()
        updates.checkOnOpen()
        updates.checkNow()
        assertEquals(1, work.size)
        work.removeFirst()()
        assertEquals(UpdatePhase.UP_TO_DATE, updates.state.phase)
    }

    @Test fun foundUpdateOpensTheDialog() {
        latest = { newer }
        val updates = viewModel()
        updates.checkOnOpen()
        assertTrue(updates.state.isDialogVisible)
        assertEquals(newer, updates.state.release)
    }

    @Test fun disabledSettingOnlyStopsTheAutomaticCheck() {
        checksOnOpen = false
        val updates = viewModel()
        updates.checkOnOpen()
        assertEquals(0, fetches)
        updates.checkNow()
        assertEquals(1, fetches)
    }

    @Test fun reopeningSoonDoesNotAskAgain() {
        val updates = viewModel()
        updates.checkOnOpen()
        updates.checkOnOpen()
        assertEquals(1, fetches)
        now += 2 * 60 * 60_000L
        updates.checkOnOpen()
        assertEquals(2, fetches)
    }

    @Test fun installsAfterDownloading() {
        latest = { newer }
        val updates = viewModel()
        updates.checkNow()
        updates.installUpdate()
        assertEquals(1, installer.installs)
        assertEquals(UpdatePhase.INSTALLING, updates.state.phase)
    }

    @Test fun asksForPermissionBeforeInstalling() {
        latest = { newer }
        installer.allowed = false
        val updates = viewModel()
        updates.checkNow()
        updates.installUpdate()
        assertEquals(UpdatePhase.NEEDS_PERMISSION, updates.state.phase)
        assertEquals(0, installer.installs)
    }

    @Test fun cancelledDownloadIsNotInstalled() {
        latest = { newer }
        val updates = viewModel()
        updates.checkNow()
        later = true
        updates.installUpdate()
        updates.cancelDownload()
        work.removeFirst()()
        assertEquals(0, installer.installs)
        assertEquals(UpdatePhase.AVAILABLE, updates.state.phase)
        assertFalse(updates.state.isDialogVisible)
    }

    @Test fun closedInstallerOffersTheUpdateAgain() {
        latest = { newer }
        val updates = viewModel()
        updates.checkNow()
        updates.installUpdate()
        UpdateReceiver.listener!!(InstallResult.Cancelled)
        assertEquals(UpdatePhase.AVAILABLE, updates.state.phase)
    }

    @Test fun returnFromTheInstallerOffersAWayOut() {
        latest = { newer }
        val updates = viewModel()
        updates.checkNow()
        updates.installUpdate()
        // Installing without a confirmation can't be called off.
        updates.onReturn()
        updates.cancelInstall()
        assertEquals(UpdatePhase.INSTALLING, updates.state.phase)
        UpdateReceiver.listener!!(InstallResult.Confirming)
        assertFalse(updates.state.isInstallCancellable)
        // It may have been confirmed: the installation is left alone.
        updates.onReturn()
        assertEquals(UpdatePhase.INSTALLING, updates.state.phase)
        assertTrue(updates.state.isInstallCancellable)
        assertEquals(0, installer.discards)
        updates.cancelInstall()
        assertEquals(UpdatePhase.AVAILABLE, updates.state.phase)
        assertEquals(1, installer.discards)
    }

    @Test fun asksForPermissionWhereRootFailed() {
        latest = { newer }
        installer.installError = InstallNotAllowedException()
        val updates = viewModel()
        updates.checkNow()
        updates.installUpdate()
        assertEquals(UpdatePhase.NEEDS_PERMISSION, updates.state.phase)
    }

    @Test fun refusedUpdateSaysWhy() {
        latest = { newer }
        installer.installError = UpdateException(UpdateProblem.DOES_NOT_FIT)
        val updates = viewModel()
        updates.checkNow()
        updates.installUpdate()
        assertEquals(UpdatePhase.INSTALL_FAILED, updates.state.phase)
        assertEquals(UpdateProblem.DOES_NOT_FIT, updates.state.problem)
    }

    @Test fun fullStorageIsNotTakenForABadConnection() {
        latest = { newer }
        installer.downloadError = UpdateException(UpdateProblem.NO_SPACE)
        val updates = viewModel()
        updates.checkNow()
        updates.installUpdate()
        assertEquals(UpdatePhase.INSTALL_FAILED, updates.state.phase)
        assertEquals(UpdateProblem.NO_SPACE, updates.state.problem)
    }
}
