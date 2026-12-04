package app.reader404.ui

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.view.View
import android.webkit.ValueCallback
import android.webkit.WebView
import java.util.WeakHashMap
import kotlin.math.min
import kotlin.math.sqrt

/** Fade a bounded viewport capture into reflowed code, without capturing the full document. */
internal class WrapTransition(@JvmField val view: WebView) {
    @JvmField val fade = ZoomTransition()
    @JvmField var bitmap: Bitmap? = null
    @JvmField var cover: BitmapDrawable? = null
    @JvmField var closed = false
    @JvmField
    val detach =
        object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) {}

            override fun onViewDetachedFromWindow(view: View) {
                cancel(this@WrapTransition.view)
            }
        }

    fun finish() {
        if (closed) return
        closed = true
        view.removeOnAttachStateChangeListener(detach)
        cover?.let { view.overlay.remove(it) }
        bitmap = null
        cover = null
        if (active[view] === this) active.remove(view)
    }

    companion object {
        const val MAX_PIXELS = 1500000
        @JvmField val active = WeakHashMap<WebView, WrapTransition>()

        @JvmStatic
        fun hold(view: WebView): WrapTransition? {
            cancel(view)
            if (!ValueAnimator.areAnimatorsEnabled()) return null
            val transition = WrapTransition(view)
            if (ValueAnimator.areAnimatorsEnabled() && view.width > 0 && view.height > 0)
                try {
                    val scale =
                        min(
                            1.0,
                            sqrt(MAX_PIXELS.toDouble() / (view.width.toDouble() * view.height)),
                        )
                    val bitmap =
                        Bitmap.createBitmap(
                            (view.width * scale).toInt().coerceAtLeast(1),
                            (view.height * scale).toInt().coerceAtLeast(1),
                            Bitmap.Config.ARGB_8888,
                        )
                    transition.bitmap = bitmap
                    val canvas = Canvas(bitmap)
                    canvas.scale(scale.toFloat(), scale.toFloat())
                    view.draw(canvas)
                    val cover = BitmapDrawable(view.resources, bitmap)
                    transition.cover = cover
                    cover.setBounds(0, 0, view.width, view.height)
                    view.overlay.add(cover)
                    active[view] = transition
                    view.addOnAttachStateChangeListener(transition.detach)
                    view.postDelayed({ if (!transition.fade.running()) transition.finish() }, 1500)
                } catch (_: RuntimeException) {
                    transition.finish()
                } catch (_: OutOfMemoryError) {
                    transition.finish()
                }
            return transition
        }

        fun pending(view: WebView): Boolean = active.containsKey(view)

        fun reveal(view: WebView) {
            val transition = active[view] ?: return
            view.postVisualStateCallback(0, object : WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) {
                    if (active[view] !== transition || transition.closed) return
                    transition.fade.start(view.context, 255f, 0f,
                        { transition.cover?.alpha = Math.round(it) }, transition::finish)
                }
            })
        }

        @JvmStatic
        fun evaluate(view: WebView, script: String, callback: ValueCallback<String>?) {
            val transition = hold(view)
            if (transition == null) {
                view.evaluateJavascript(script) { result ->
                    (view.context as? app.reader404.MainActivity)?.refreshSourceWrap(view)
                    callback?.onReceiveValue(result)
                }
                return
            }
            view.evaluateJavascript(script) { result ->
                (view.context as? app.reader404.MainActivity)?.refreshSourceWrap(view)
                callback?.onReceiveValue(result)
                if (transition.cover == null || transition.closed || result == "false")
                    transition.finish()
                else
                    view.postOnAnimation {
                        if (!transition.closed)
                            transition.fade.start(
                                view.context,
                                255f,
                                0f,
                                { transition.cover?.alpha = Math.round(it) },
                                transition::finish,
                            )
                    }
            }
        }

        @JvmStatic
        fun cancel(view: WebView) {
            active.remove(view)?.let {
                it.fade.cancel()
                it.finish()
            }
        }
    }
}
