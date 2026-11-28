package app.minimalf1.tvplayer

import android.view.KeyEvent
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer

/**
 * Previous playback remote. Center played and paused. A short press on the
 * front and back keys skipped 10 seconds, and holding them scrubbed.
 * The player now uses the stock controls. This stays so that map can be restored.
 */
@OptIn(UnstableApi::class)
class CustomRemotePlayer(
    private val player: () -> ExoPlayer?,
    private val show: (String) -> Unit,
) {
    private var seekScrubbing = false

    fun handle(event: KeyEvent): Boolean {
        if (isCenterKey(event.keyCode)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) togglePlay()
            return true
        }
        val direction = seekDirection(event.keyCode)
        if (direction != 0) return onSeekKey(event, direction)
        return false
    }

    private fun togglePlay() {
        val exo = player() ?: return
        exo.playWhenReady = !exo.playWhenReady
        show(if (exo.playWhenReady) "Playing" else "Paused")
    }

    private fun onSeekKey(event: KeyEvent, direction: Int): Boolean {
        val exo = player() ?: return true
        if (!exo.isCurrentMediaItemSeekable) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) show("Live")
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (event.repeatCount == 0) {
                seekScrubbing = false
            } else {
                seekScrubbing = true
                nudge(exo, direction * 500L)
            }
            return true
        }
        if (event.action == KeyEvent.ACTION_UP) {
            if (!seekScrubbing) nudge(exo, direction * 10_000L)
            seekScrubbing = false
        }
        return true
    }

    private fun nudge(exo: ExoPlayer, deltaMs: Long) {
        val duration = exo.duration
        val target = exo.currentPosition + deltaMs
        val clamped = if (duration > 0) target.coerceIn(0L, duration) else target.coerceAtLeast(0L)
        exo.seekTo(clamped)
        val label = if (seekScrubbing) formatTime(clamped) else formatTime(clamped) + if (deltaMs > 0) "  +10s" else "  −10s"
        show(label)
    }

    private fun isCenterKey(keyCode: Int): Boolean =
        keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
            keyCode == KeyEvent.KEYCODE_ENTER ||
            keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER ||
            keyCode == KeyEvent.KEYCODE_BUTTON_A ||
            keyCode == KeyEvent.KEYCODE_BUTTON_SELECT ||
            keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE

    private fun seekDirection(keyCode: Int): Int = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_LEFT,
        KeyEvent.KEYCODE_MEDIA_REWIND,
        KeyEvent.KEYCODE_MEDIA_PREVIOUS,
        KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD,
        -> -1
        KeyEvent.KEYCODE_DPAD_RIGHT,
        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
        KeyEvent.KEYCODE_MEDIA_NEXT,
        KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD,
        -> 1
        else -> 0
    }

    private fun formatTime(positionMs: Long): String {
        val total = positionMs.coerceAtLeast(0L) / 1000L
        val hours = total / 3600
        val minutes = (total % 3600) / 60
        val seconds = total % 60
        return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds) else "%d:%02d".format(minutes, seconds)
    }
}
