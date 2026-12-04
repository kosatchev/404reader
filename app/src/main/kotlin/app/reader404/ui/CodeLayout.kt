package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.reader.ReadingSwipe

import android.view.GestureDetector
import android.view.MotionEvent
import android.webkit.WebView

/** Native double tap changes generated code layout; authored scripts remain forbidden. */
internal object CodeLayout {
    const val WRAP_PREFERENCE = "code_wrap"

    fun restore(view: WebView, done: () -> Unit = {}) {
        val app = view.context as? MainActivity ?: return
        val wrapped = app.prefs.getBoolean(WRAP_PREFERENCE, false)
        view.evaluateJavascript("document.body.classList.toggle('code-wrap', $wrapped)") { done() }
    }

    const val TOGGLE =
        "(function(){var lines=document.querySelectorAll('.line,.md-line'),a=null;for(var" +
            " i=0;i<lines.length;i++){" +
            "if(lines[i].getBoundingClientRect().bottom>0){a=lines[i];break}}var" +
            " y=a?a.getBoundingClientRect().top:0;document.body.classList.toggle('code-wrap');" +
            "window.scrollTo(0,window.scrollY+(a?a.getBoundingClientRect().top-y:0));})()"

    @JvmStatic
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    fun attach(view: WebView) {
        view.settings.javaScriptEnabled = true
        var sequence = false
        val bookmarks =
            ReadingSwipe(
                view,
                { direction ->
                    (view.context as? MainActivity)?.bookmarks?.step(direction)
                },
                false,
            )
        val taps =
            GestureDetector(
                view.context,
                object : GestureDetector.SimpleOnGestureListener() {
                    override fun onDown(event: MotionEvent): Boolean = true

                    override fun onDoubleTap(event: MotionEvent): Boolean {
                        sequence = true
                        WrapTransition.evaluate(view, TOGGLE, null)
                        val cancel = MotionEvent.obtain(event)
                        cancel.action = MotionEvent.ACTION_CANCEL
                        view.onTouchEvent(cancel)
                        cancel.recycle()
                        return true
                    }
                },
            )
        view.setOnTouchListener { _, event ->
            val action = event.actionMasked
            if (action == MotionEvent.ACTION_DOWN) sequence = false
            if (event.pointerCount == 1) taps.onTouchEvent(event)
            else {
                val cancel = MotionEvent.obtain(event)
                cancel.action = MotionEvent.ACTION_CANCEL
                taps.onTouchEvent(cancel)
                cancel.recycle()
            }
            var consumed = sequence
            val app = view.context as? MainActivity
            if (!consumed && app != null && app.bookmarks.mode()) consumed = bookmarks.touch(event)
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)
                sequence = false
            consumed
        }
    }
}
