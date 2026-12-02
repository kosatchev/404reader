package app.reader404.ui

import app.reader404.MainActivity

/** Model commands for non-UI format tests; ModalComposeTest exercises the actual controls. */
internal object ReaderTestDialogs {
    @JvmStatic fun message(app: MainActivity): String = (app.prompt as ReaderModal.Message).message

    @JvmStatic
    fun positive(app: MainActivity) {
        val prompt = app.prompt ?: error("No reader prompt")
        app.dismissPrompt()
        when (prompt) {
            is ReaderModal.Message -> prompt.positive.run.run()
            is ReaderModal.Text -> prompt.copyText()
            else -> error("Unexpected prompt $prompt")
        }
    }

    @JvmStatic
    fun negative(app: MainActivity) {
        val prompt = app.prompt as ReaderModal.Message
        app.dismissPrompt()
        prompt.negative?.run?.run()
    }

    @JvmStatic
    fun password(app: MainActivity, value: String) {
        val prompt = app.prompt as ReaderModal.Password
        app.dismissPrompt()
        prompt.submit(value)
    }
}
