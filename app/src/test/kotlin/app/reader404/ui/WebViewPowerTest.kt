package app.reader404.ui

import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class WebViewPowerTest {
    private class Browser(private val owner: WebViewPower) : WebView(ApplicationProvider.getApplicationContext()) {
        var pauses = 0; var resumes = 0; var timerPauses = 0; var timerResumes = 0
        override fun onPause() { pauses++ }
        override fun onResume() { resumes++ }
        override fun pauseTimers() { timerPauses++ }
        override fun resumeTimers() { timerResumes++ }
        override fun destroy() { owner.forget(this); super.destroy() }
    }
    @Test fun backgroundPausesOnceAndReturningResumes() {
        val power = WebViewPower(); val view = Browser(power)
        power.update(listOf(view), setOf(view))
        power.update(listOf(view), emptySet())
        power.update(listOf(view), emptySet())
        assertEquals(1, view.pauses); assertEquals(1, view.timerPauses)
        power.update(listOf(view), setOf(view))
        assertEquals(2, view.resumes); assertEquals(2, view.timerResumes)
        view.destroy()
    }
    @Test fun hidingOneOfTwoViewsDoesNotPauseVisibleViewTimers() {
        val power = WebViewPower(); val page = Browser(power); val code = Browser(power)
        power.update(listOf(page, code), setOf(page, code))
        power.update(listOf(page, code), setOf(code))
        assertEquals(1, page.pauses); assertEquals(0, code.pauses)
        assertEquals(0, page.timerPauses + code.timerPauses)
        power.update(listOf(page, code), emptySet())
        assertEquals(1, page.timerPauses + code.timerPauses)
        page.destroy(); code.destroy()
    }
    @Test fun replacingPausedDocumentResumesTimersWithoutCallingDestroyedView() {
        val power = WebViewPower(); val old = Browser(power); val next = Browser(power)
        power.update(listOf(old), emptySet()); old.destroy()
        power.update(emptyList(), emptySet())
        power.update(listOf(next), setOf(next))
        assertEquals(1, next.resumes); assertEquals(1, next.timerResumes)
        assertEquals(1, old.pauses)
        next.destroy()
    }

    @Test fun closingTheLastIdlePageBalancesItsPauseBeforeTheNextPageLoads() {
        val power = WebViewPower()
        val page = Browser(power)
        power.update(listOf(page), setOf(page))
        power.idle(page, true)
        assertEquals(1, page.timerPauses)
        val before = page.timerResumes
        page.destroy()
        assertEquals(before + 1, page.timerResumes)
        power.update(emptyList(), emptySet())
        assertEquals(before + 1, page.timerResumes)
    }

    @Test fun closingOneOfTwoPausedWindowsLeavesTheOtherAsleep() {
        val first = WebViewPower()
        val second = WebViewPower()
        val left = Browser(first)
        val right = Browser(second)
        first.update(listOf(left), emptySet())
        second.update(listOf(right), emptySet())
        val before = left.timerResumes + right.timerResumes
        left.destroy()
        assertEquals(before, left.timerResumes + right.timerResumes)
        right.destroy()
        assertEquals(before + 1, left.timerResumes + right.timerResumes)
    }
    @Test fun idleViewSleepsOnceAndInputWakesTimers() {
        val power = WebViewPower(); val view = Browser(power)
        power.update(listOf(view), setOf(view))
        power.idle(view, true); power.idle(view, true)
        assertEquals(1, view.timerPauses)
        power.wake(view); power.wake(view)
        assertEquals(2, view.timerResumes)
        assertEquals(0, view.pauses) // Visible idle does not invoke the lifecycle pause.
        view.destroy()
    }
    @Test fun allVisibleViewsMustBeIdleBeforeGlobalTimersPause() {
        val power = WebViewPower(); val page = Browser(power); val code = Browser(power)
        power.update(listOf(page, code), setOf(page, code))
        power.idle(page, true)
        assertEquals(0, page.timerPauses + code.timerPauses)
        power.idle(code, true)
        assertEquals(1, page.timerPauses + code.timerPauses)
        power.wake(code)
        assertEquals(2, page.timerResumes + code.timerResumes)
        page.destroy(); code.destroy()
    }
    @Test fun hiddenViewCannotWakeProcessButReturningToItCan() {
        val power = WebViewPower(); val view = Browser(power)
        power.update(listOf(view), setOf(view)); power.idle(view, true)
        power.update(listOf(view), emptySet()); power.wake(view)
        assertEquals(1, view.timerResumes)
        power.update(listOf(view), setOf(view))
        assertEquals(2, view.timerResumes)
        view.destroy()
    }
    @Test fun closingActiveInspectorLeavesIdlePageAsleep() {
        val power = WebViewPower(); val page = Browser(power); val inspector = Browser(power)
        power.update(listOf(page, inspector), setOf(page, inspector))
        power.idle(page, true); val before = page.timerResumes
        power.forget(inspector); inspector.destroy()
        assertEquals(1, page.timerPauses)
        power.update(listOf(page), setOf(page)); power.wake(page)
        assertEquals(before + 1, page.timerResumes)
        page.destroy()
    }

    @Test fun anIndexRenderKeepsTimersOnlyForItsOwnedWork() {
        val power = WebViewPower(); val page = Browser(power); val index = Browser(power)
        power.update(listOf(page), setOf(page)); power.idle(page, true)
        assertEquals(1, page.timerPauses)
        val work = power.work(index)
        assertEquals(2, page.timerResumes)
        power.update(listOf(page), emptySet())
        assertEquals(1, page.timerPauses)
        work.close(); work.close()
        assertEquals(2, page.timerPauses)
        power.forget(index); index.destroy(); page.destroy()
    }

    @Test fun separateWindowOwnersShareOneClockAndOnlySleepWhenBothAreIdle() {
        val first = WebViewPower(); val second = WebViewPower()
        val left = Browser(first); val right = Browser(second)
        try {
            first.update(listOf(left), setOf(left))
            second.update(listOf(right), setOf(right))
            first.update(listOf(left), emptySet())
            assertEquals(0, left.timerPauses + right.timerPauses)
            second.idle(right, true)
            assertEquals(1, left.timerPauses + right.timerPauses)
            first.update(listOf(left), setOf(left))
            assertEquals(2, left.timerResumes + right.timerResumes)
            right.destroy()
            assertEquals(1, left.timerPauses + right.timerPauses)
        } finally { left.destroy(); right.destroy() }
    }

    @Test fun renderWorkFromAnotherOwnerKeepsTheSharedClockUntilItsLeaseCloses() {
        val first = WebViewPower(); val second = WebViewPower()
        val page = Browser(first); val index = Browser(second)
        try {
            first.update(listOf(page), setOf(page))
            first.idle(page, true)
            val lease = second.work(index)
            assertEquals(2, page.timerResumes + index.timerResumes)
            first.update(listOf(page), emptySet())
            second.update(emptyList(), emptySet())
            assertEquals(1, page.timerPauses + index.timerPauses)
            lease.close(); lease.close()
            assertEquals(2, page.timerPauses + index.timerPauses)
        } finally { page.destroy(); index.destroy() }
    }

}
