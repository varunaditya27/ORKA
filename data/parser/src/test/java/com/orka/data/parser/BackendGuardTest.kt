package com.orka.data.parser

import android.app.ApplicationExitInfo
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BackendGuardTest {
    private val prefs = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("guard", Context.MODE_PRIVATE)
    private val both = listOf("gpu", "cpu")

    /** The app as it starts again after ending for [reason]. */
    private fun restart(reason: Int?, at: Long = 200) = BackendGuard(prefs, clock = { 100 }) { reason?.let { ProcessExit(it, at) } }

    @Test
    fun aDriverThatCrashedTheAppIsNotTriedAgain() {
        restart(null).begin("m", "gpu")
        assertThat(restart(ApplicationExitInfo.REASON_CRASH_NATIVE).usable("m", both)).containsExactly("cpu")
        assertThat(restart(null).usable("m", both)).containsExactly("cpu")
        // Another model may well run.
        assertThat(restart(null).usable("other", both)).isEqualTo(both)
    }

    @Test
    fun runningOutOfMemoryCountsTheSecondTime() {
        restart(null).begin("m", "gpu")
        val guard = restart(ApplicationExitInfo.REASON_LOW_MEMORY)
        assertThat(guard.usable("m", both)).isEqualTo(both)
        guard.begin("m", "gpu")
        assertThat(restart(ApplicationExitInfo.REASON_LOW_MEMORY).usable("m", both)).containsExactly("cpu")
    }

    @Test
    fun swipingTheAppAwayWhileItLoadsIsNotHeldAgainstTheModel() {
        repeat(3) { restart(ApplicationExitInfo.REASON_USER_REQUESTED).begin("m", "gpu") }
        assertThat(restart(ApplicationExitInfo.REASON_USER_REQUESTED).usable("m", both)).isEqualTo(both)
    }

    @Test
    fun anOlderCrashIsSomeoneElses() {
        restart(null).begin("m", "gpu")
        assertThat(restart(ApplicationExitInfo.REASON_CRASH_NATIVE, at = 50).usable("m", both)).isEqualTo(both)
    }

    @Test
    fun workingWipesTheSlateAndSoDoesAskingAgain() {
        restart(null).begin("m", "gpu")
        restart(ApplicationExitInfo.REASON_LOW_MEMORY).worked("m", "gpu")
        restart(null).begin("m", "gpu")
        assertThat(restart(ApplicationExitInfo.REASON_LOW_MEMORY).usable("m", both)).isEqualTo(both)

        restart(null).begin("m", "gpu")
        val guard = restart(ApplicationExitInfo.REASON_CRASH_NATIVE)
        guard.forgive()
        assertThat(guard.usable("m", both)).isEqualTo(both)
    }

    @Test
    fun finishingNormallyLeavesNothingToBlame() {
        restart(null).apply { begin("m", "gpu"); end() }
        assertThat(restart(ApplicationExitInfo.REASON_CRASH_NATIVE).usable("m", both)).isEqualTo(both)
    }
}
