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
    private class Browser : WebView(ApplicationProvider.getApplicationContext()) {
        var pauses = 0; var resumes = 0; var timerPauses = 0; var timerResumes = 0
        override fun onPause() { pauses++ }
        override fun onResume() { resumes++ }
        override fun pauseTimers() { timerPauses++ }
        override fun resumeTimers() { timerResumes++ }
    }
    @Test fun backgroundPausesOnceAndReturningResumes() {
        val power = WebViewPower(); val view = Browser()
        power.update(listOf(view), setOf(view))
        power.update(listOf(view), emptySet())
        power.update(listOf(view), emptySet())
        assertEquals(1, view.pauses); assertEquals(1, view.timerPauses)
        power.update(listOf(view), setOf(view))
        assertEquals(2, view.resumes); assertEquals(2, view.timerResumes)
        view.destroy()
    }
    @Test fun hidingOneOfTwoViewsDoesNotPauseVisibleViewTimers() {
        val power = WebViewPower(); val page = Browser(); val code = Browser()
        power.update(listOf(page, code), setOf(page, code))
        power.update(listOf(page, code), setOf(code))
        assertEquals(1, page.pauses); assertEquals(0, code.pauses)
        assertEquals(0, page.timerPauses + code.timerPauses)
        power.update(listOf(page, code), emptySet())
        assertEquals(1, page.timerPauses + code.timerPauses)
        page.destroy(); code.destroy()
    }
    @Test fun replacingPausedDocumentResumesTimersWithoutCallingDestroyedView() {
        val power = WebViewPower(); val old = Browser(); val next = Browser()
        power.update(listOf(old), emptySet()); old.destroy()
        power.update(emptyList(), emptySet())
        power.update(listOf(next), setOf(next))
        assertEquals(1, next.resumes); assertEquals(1, next.timerResumes)
        assertEquals(1, old.pauses)
        next.destroy()
    }
    @Test fun idleViewSleepsOnceAndInputWakesTimers() {
        val power = WebViewPower(); val view = Browser()
        power.update(listOf(view), setOf(view))
        power.idle(view, true); power.idle(view, true)
        assertEquals(1, view.timerPauses)
        power.wake(view); power.wake(view)
        assertEquals(2, view.timerResumes)
        assertEquals(0, view.pauses) // Visible idle does not invoke the lifecycle pause.
        view.destroy()
    }
    @Test fun allVisibleViewsMustBeIdleBeforeGlobalTimersPause() {
        val power = WebViewPower(); val page = Browser(); val code = Browser()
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
        val power = WebViewPower(); val view = Browser()
        power.update(listOf(view), setOf(view)); power.idle(view, true)
        power.update(listOf(view), emptySet()); power.wake(view)
        assertEquals(1, view.timerResumes)
        power.update(listOf(view), setOf(view))
        assertEquals(2, view.timerResumes)
        view.destroy()
    }
    @Test fun closingActiveInspectorLeavesIdlePageAsleep() {
        val power = WebViewPower(); val page = Browser(); val inspector = Browser()
        power.update(listOf(page, inspector), setOf(page, inspector))
        power.idle(page, true); val before = page.timerResumes
        power.forget(inspector); inspector.destroy()
        assertEquals(1, page.timerPauses)
        power.update(listOf(page), setOf(page)); power.wake(page)
        assertEquals(before + 1, page.timerResumes)
        page.destroy()
    }

}
