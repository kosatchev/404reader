package app.reader404.ui

import app.reader404.MainActivity

import android.webkit.WebView

/** Generated code wrapping is controlled by explicit toolbar actions. */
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

}
