package chromahub.rhythm.app.infrastructure.cast.dlna

import android.content.Context
import android.net.Uri
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import chromahub.rhythm.app.infrastructure.audio.dsp.RhythmAudioSinkCoordinator
import chromahub.rhythm.app.infrastructure.audio.viper.ViperAudioProcessor
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.*

/**
 * Follows the local player and casts each track as a DSP-processed file.
 * The playback service sets the two providers; both are called on the main thread.
 */
object DlnaFileCast {
    @Volatile var playerProvider: (() -> Player?)? = null
    @Volatile var processorProvider: (() -> List<AudioProcessor>)? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var follower: Job? = null
    private var file: File? = null

    private data class Now(val id: String, val playing: Boolean, val positionMs: Long, val speed: Float)

    private fun now(): Now? {
        val p = playerProvider?.invoke() ?: return null
        val item = p.currentMediaItem ?: return null
        return Now(item.mediaId, p.playWhenReady, p.currentPosition, p.playbackParameters.speed)
    }

    /** True when the renderer is playing the file. False means: use the live PCM path. */
    suspend fun start(context: Context, renderer: DlnaRenderer, onFailed: () -> Unit): Boolean {
        stop()
        val app = context.applicationContext
        val first = withContext(Dispatchers.Main) { send(app, renderer) } ?: run {
            release()   // never leave local audio muted after a failure
            return false
        }
        follower = scope.launch {
            var last = first
            var lastAt = System.currentTimeMillis()
            while (isActive) {
                delay(500)
                val current = now() ?: continue
                val time = System.currentTimeMillis()
                val expected = last.positionMs +
                    if (last.playing) ((time - lastAt) * last.speed).toLong() else 0L
                if (current.id != last.id) {
                    last = send(app, renderer) ?: run {
                        release()
                        onFailed()
                        return@launch
                    }
                    lastAt = System.currentTimeMillis()
                    continue
                }
                if (current.playing != last.playing) {
                    withContext(Dispatchers.IO) {
                        if (current.playing) DlnaSmartCast.resume() else DlnaSmartCast.pause()
                    }
                }
                if (abs(current.positionMs - expected) > 3_000) {
                    // The file already has the speed applied, so convert the position
                    withContext(Dispatchers.IO) {
                        DlnaSmartCast.seek((current.positionMs / current.speed).toLong())
                    }
                }
                last = current
                lastAt = time
            }
        }
        return true
    }

    suspend fun stop() {
        follower?.cancelAndJoin()
        follower = null
        release()
    }

    private suspend fun release() {
        withContext(Dispatchers.IO) {
            DlnaSmartCast.stop()
            file?.delete()
            file = null
        }
        RhythmAudioSinkCoordinator.setDlnaOutputEnabled(false)
    }

    /** Runs on Main. Holds local playback while the file is prepared, then syncs. */
    private suspend fun send(context: Context, renderer: DlnaRenderer): Now? {
        val player = playerProvider?.invoke() ?: return null
        val item = player.currentMediaItem ?: return null
        val uri: Uri = item.localConfiguration?.uri ?: item.requestMetadata.mediaUri ?: return null
        val sink = renderer.capabilityProfile?.sinkProtocolInfo?.joinToString(",") ?: return null
        val wav = DlnaSmartCast.pickMime("audio/wav", sink) != null
        val l16 = !wav && DlnaSmartCast.pickMime("audio/L16", sink) != null
        if (!wav && !l16) return null

        val processors = processorProvider?.invoke() ?: return null
        val meta = item.mediaMetadata
        val duration = player.duration.takeIf { it > 0 } ?: meta.durationMs ?: 0L
        val wasPlaying = player.playWhenReady
        val startMs = player.currentPosition
        val speed = player.playbackParameters.speed
        player.pause()
        var sent = false
        try {
            sent = withContext(Dispatchers.IO) {
                val job = coroutineContext.job
                val (rendered, mime) = DlnaDspRenderer.render(context, uri, processors, l16) { !job.isActive }
                val old = file
                file = rendered
                val track = CastTrack(
                    uri = Uri.fromFile(rendered),
                    title = meta.title?.toString() ?: "Unknown",
                    artist = meta.artist?.toString().orEmpty(),
                    album = meta.albumTitle?.toString().orEmpty(),
                    durationMs = (duration / speed).toLong(),
                    mime = mime,
                    artUri = meta.artworkUri
                )
                RhythmAudioSinkCoordinator.setDlnaOutputEnabled(true)
                val ok = DlnaSmartCast.play(
                    context, renderer.controlUrl.toString(), sink, track, DlnaDiagnosticLog::record
                )
                old?.delete()
                if (ok && startMs > 3_000) DlnaSmartCast.seek((startMs / speed).toLong())
                if (ok && !wasPlaying) DlnaSmartCast.pause()
                ok
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DlnaDiagnosticLog.record("DLNA file cast failed", e)
        } finally {
            processors.forEach { (it as? ViperAudioProcessor)?.setParent(null) }
            if (wasPlaying) player.play()
        }
        return if (sent) Now(item.mediaId, wasPlaying, startMs, speed) else null
    }
}
