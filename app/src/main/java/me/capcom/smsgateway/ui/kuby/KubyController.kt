package me.capcom.smsgateway.ui.kuby

import android.animation.Animator
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.view.isInvisible
import me.capcom.smsgateway.R
import kotlin.random.Random

/**
 * Kuby, the gateway's mascot.
 *
 * Kuby floats, blinks, and changes expression with the gateway's state:
 * asleep when it is off, happy when it is online, worried when something
 * needs a fix. [celebrate] is the short hop for a message going through.
 *
 * Every loop stops in [stop], and nothing loops at all when the phone has
 * animations turned off: Kuby then just shows the right face.
 */
class KubyController(
    private val body: View,
    private val image: ImageView,
    private val eyeLeft: ImageView,
    private val eyeRight: ImageView,
    private val shadow: View,
) {
    enum class Mood { ASLEEP, HAPPY, WORRIED }

    private val handler = Handler(Looper.getMainLooper())
    /** How big Kuby is drawn next to the full-size artwork: 0.5 for a half-size Kuby. */
    var motionScale = 1f
        set(value) {
            if (field == value) return
            field = value
            if (running) restartLoops()
        }

    // Every distance Kuby travels is in dp of the full-size artwork, scaled to the size shown.
    private val density get() = body.resources.displayMetrics.density * motionScale
    private val loops = mutableListOf<Animator>()

    private var mood: Mood? = null
    private var running = false

    init {
        // The eyes were cut out of the artwork; these fractions put them back in place.
        // Kuby can change size (the compact view fits it to the screen), so they follow.
        body.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) {
                body.post {
                    place(eyeLeft, EYE_LEFT)
                    place(eyeRight, EYE_RIGHT)
                }
            }
        }
    }

    private val motionAllowed: Boolean
        get() = Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ValueAnimator.areAnimatorsEnabled()

    fun setMood(newMood: Mood) {
        val previous = mood
        if (previous == newMood) return
        mood = newMood

        val wasAwake = previous != null && previous != Mood.ASLEEP
        val isAwake = newMood != Mood.ASLEEP

        if (previous == null || !motionAllowed) {
            showFace(isAwake)
        } else if (wasAwake != isAwake) {
            // Waking up or falling asleep: one cross-fade between the two bodies.
            image.animate().cancel()
            image.animate().alpha(0f).setDuration(FADE_MS).withEndAction {
                showFace(isAwake)
                image.animate().alpha(1f).setDuration(FADE_MS).start()
            }.start()
        }

        tiltEyes(newMood)
        if (running) restartLoops()
    }

    /** A short hop with wide eyes: a message just went out or came in. */
    fun celebrate() {
        if (!motionAllowed || mood == Mood.ASLEEP) return

        body.animate().cancel()
        body.scaleX = 0.94f
        body.scaleY = 0.94f
        body.animate().scaleX(1f).scaleY(1f)
            .setInterpolator(OvershootInterpolator(4f))
            .setDuration(420)
            .start()

        listOf(eyeLeft, eyeRight).forEach { eye ->
            eye.animate().cancel()
            eye.scaleX = 1.35f
            eye.scaleY = 1.35f
            eye.animate().scaleX(1f).scaleY(1f).setDuration(420).start()
        }
    }

    fun start() {
        if (running) return
        running = true
        restartLoops()
    }

    fun stop() {
        running = false
        cancelLoops()
        body.animate().cancel()
        image.animate().cancel()
        image.alpha = 1f
        eyeLeft.animate().cancel()
        eyeRight.animate().cancel()
        body.translationX = 0f
        body.translationY = 0f
        body.rotation = 0f
        body.scaleX = 1f
        body.scaleY = 1f
        shadow.scaleX = 1f
        shadow.alpha = 1f
    }

    private fun showFace(isAwake: Boolean) {
        // The resting artwork has its eyes painted in; the awake one uses the separate eyes.
        image.setImageResource(if (isAwake) R.drawable.kuby_online_body else R.drawable.kuby_offline)
        eyeLeft.isInvisible = !isAwake
        eyeRight.isInvisible = !isAwake
    }

    private fun tiltEyes(mood: Mood) {
        // Worried: the eyes lean outwards and drop a little. Happy: upright.
        val tilt = if (mood == Mood.WORRIED) WORRIED_TILT else 0f
        val drop = if (mood == Mood.WORRIED) 2f * density else 0f
        val duration = if (motionAllowed) 220L else 0L

        eyeLeft.animate().rotation(-tilt).translationY(drop).setDuration(duration).start()
        eyeRight.animate().rotation(tilt).translationY(drop).setDuration(duration).start()
    }

    private fun restartLoops() {
        cancelLoops()
        if (!motionAllowed) return

        val current = mood ?: return
        val asleep = current == Mood.ASLEEP

        // Weightless: a slow rise and fall, with a slower sway that never lines up with it.
        val rise = (if (asleep) 3f else 7f) * density
        loops += ObjectAnimator.ofFloat(body, View.TRANSLATION_Y, -rise, rise).apply {
            duration = if (asleep) 5200 else 3200
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener {
                // The shadow tightens as Kuby rises and spreads as it sinks.
                val height = 1f - (body.translationY + rise) / (2 * rise)
                shadow.scaleX = 1f - 0.08f * height
                shadow.alpha = 1f - 0.25f * height
            }
        }
        if (!asleep) {
            loops += ObjectAnimator.ofFloat(body, View.ROTATION, -1.4f, 1.4f).apply {
                duration = 4700
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                interpolator = AccelerateDecelerateInterpolator()
            }
        }
        loops.forEach { it.start() }

        if (!asleep) scheduleBlink()
        if (current == Mood.WORRIED) scheduleShiver()
    }

    private fun cancelLoops() {
        handler.removeCallbacksAndMessages(null)
        loops.forEach { it.cancel() }
        loops.clear()
    }

    private fun scheduleBlink() {
        handler.postDelayed({
            if (!running || mood == Mood.ASLEEP) return@postDelayed
            blink(twice = Random.nextInt(5) == 0)
            scheduleBlink()
        }, Random.nextLong(2400, 6200))
    }

    private fun blink(twice: Boolean) {
        listOf(eyeLeft, eyeRight).forEach { eye ->
            eye.animate().scaleY(0.1f).setDuration(BLINK_MS).withEndAction {
                eye.animate().scaleY(1f).setDuration(BLINK_MS).withEndAction {
                    if (twice && eye === eyeLeft) handler.postDelayed({ blink(false) }, 90)
                }.start()
            }.start()
        }
    }

    private fun scheduleShiver() {
        handler.postDelayed({
            if (!running || mood != Mood.WORRIED) return@postDelayed
            val nudge = 4f * density
            ObjectAnimator.ofFloat(body, View.TRANSLATION_X, 0f, -nudge, nudge, -nudge, nudge, 0f)
                .setDuration(420)
                .start()
            scheduleShiver()
        }, Random.nextLong(4500, 7500))
    }

    private fun place(eye: ImageView, spot: FloatArray) {
        val params = eye.layoutParams as FrameLayout.LayoutParams
        params.leftMargin = (spot[0] * body.width).toInt()
        params.topMargin = (spot[1] * body.height).toInt()
        params.width = (spot[2] * body.width).toInt()
        params.height = (spot[3] * body.height).toInt()
        eye.layoutParams = params
    }

    companion object {
        // x, y, width, height of each eye as a fraction of Kuby's artwork.
        private val EYE_LEFT = floatArrayOf(0.3497f, 0.1855f, 0.1275f, 0.1289f)
        private val EYE_RIGHT = floatArrayOf(0.5359f, 0.1871f, 0.1242f, 0.1226f)

        private const val WORRIED_TILT = 20f
        private const val FADE_MS = 150L
        private const val BLINK_MS = 70L
    }
}
