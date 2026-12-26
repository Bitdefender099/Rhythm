package chromahub.rhythm.app.infrastructure.cast.dlna

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Decodes a track, runs it through Rhythm's DSP/EQ processors and writes a finite file.
 * Pass NEW processor instances (never the ones the player is using), in playback order.
 * Blocking: call from a background thread. Returns the file and its MIME type.
 */
object DlnaDspRenderer {

    fun render(
        context: Context, source: Uri, processors: List<AudioProcessor>,
        l16: Boolean, cancelled: () -> Boolean
    ): Pair<File, String> {
        val target = File.createTempFile("dlna-dsp", if (l16) ".pcm" else ".wav", context.cacheDir)
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var done = false
        val chain = ArrayList<AudioProcessor>()
        var format: AudioProcessor.AudioFormat? = null
        var rate = 0
        try {
            extractor.setDataSource(context, source, null)
            val track = (0 until extractor.trackCount).first {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/")
            }
            extractor.selectTrack(track)
            val inputFormat = extractor.getTrackFormat(track)
            val decoder = MediaCodec.createDecoderByType(inputFormat.getString(MediaFormat.KEY_MIME)!!)
            codec = decoder
            decoder.configure(inputFormat, null, null, 0)
            decoder.start()

            RandomAccessFile(target, "rw").use { file ->
                if (!l16) file.write(ByteArray(44))
                val out = file.channel

                fun write(pcm: ByteBuffer) {
                    val f = format!!
                    val float = f.encoding == C.ENCODING_PCM_FLOAT
                    val step = if (float) 4 else 2
                    val frames = pcm.remaining() / (step * f.channelCount)
                    val result = ByteBuffer.allocate(frames * 4)
                        .order(if (l16) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN)
                    val start = pcm.position()
                    for (i in 0 until frames) for (ch in 0..1) {
                        val at = start + (i * f.channelCount + minOf(ch, f.channelCount - 1)) * step
                        result.putShort(
                            if (float) (pcm.getFloat(at).coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                            else pcm.getShort(at)
                        )
                    }
                    pcm.position(pcm.limit())
                    result.flip()
                    while (result.hasRemaining()) out.write(result)
                }

                fun push(index: Int, data: ByteBuffer) {
                    if (index == chain.size) return write(data)
                    val processor = chain[index]
                    while (data.hasRemaining()) {
                        val before = data.remaining()
                        processor.queueInput(data)
                        var produced = false
                        while (true) {
                            val next = processor.output
                            if (!next.hasRemaining()) break
                            produced = true
                            push(index + 1, next)
                        }
                        check(produced || data.remaining() < before) { "DSP processor stalled" }
                    }
                }

                fun setup(decoded: MediaFormat) {
                    val encoding = if (decoded.containsKey(MediaFormat.KEY_PCM_ENCODING))
                        decoded.getInteger(MediaFormat.KEY_PCM_ENCODING) else C.ENCODING_PCM_16BIT
                    var current = AudioProcessor.AudioFormat(
                        decoded.getInteger(MediaFormat.KEY_SAMPLE_RATE),
                        decoded.getInteger(MediaFormat.KEY_CHANNEL_COUNT), encoding
                    )
                    fun add(p: AudioProcessor) {
                        val output = p.configure(current)
                        p.flush(AudioProcessor.StreamMetadata.DEFAULT)
                        if (p.isActive) {
                            chain.add(p)
                            current = output
                        }
                    }
                    processors.forEach { add(it) }
                    if (current.sampleRate != 44_100 && current.sampleRate != 48_000) {
                        add(SonicAudioProcessor().apply {
                            setOutputSampleRateHz(if (current.sampleRate % 44_100 == 0) 44_100 else 48_000)
                        })
                    }
                    check(current.encoding == C.ENCODING_PCM_16BIT || current.encoding == C.ENCODING_PCM_FLOAT) {
                        "Unsupported PCM encoding ${current.encoding}"
                    }
                    format = current
                    rate = current.sampleRate
                }

                val info = MediaCodec.BufferInfo()
                var inputEnded = false
                var outputEnded = false
                while (!outputEnded) {
                    check(!cancelled()) { "Cancelled" }
                    if (!inputEnded) {
                        val i = decoder.dequeueInputBuffer(5_000)
                        if (i >= 0) {
                            val size = extractor.readSampleData(decoder.getInputBuffer(i)!!, 0)
                            if (size < 0) {
                                decoder.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputEnded = true
                            } else {
                                decoder.queueInputBuffer(i, 0, size, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                    val o = decoder.dequeueOutputBuffer(info, 5_000)
                    if (o >= 0) {
                        if (info.size > 0) {
                            if (format == null) setup(decoder.outputFormat)
                            val buffer = decoder.getOutputBuffer(o)!!
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            push(0, buffer.order(ByteOrder.nativeOrder()))
                        }
                        outputEnded = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        decoder.releaseOutputBuffer(o, false)
                    }
                }

                // Flush the tails (EQ, limiter, resampler) in order
                for (index in chain.indices) {
                    val processor = chain[index]
                    processor.queueEndOfStream()
                    var idle = 0
                    while (!processor.isEnded && idle < 1_000) {
                        val tail = processor.output
                        if (tail.hasRemaining()) push(index + 1, tail) else idle++
                    }
                }

                if (!l16) {
                    val data = (file.length() - 44).toInt()
                    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
                    header.put("RIFF".toByteArray()).putInt(data + 36).put("WAVEfmt ".toByteArray())
                    header.putInt(16).putShort(1).putShort(2).putInt(rate).putInt(rate * 4)
                    header.putShort(4).putShort(16).put("data".toByteArray()).putInt(data)
                    file.seek(0)
                    file.write(header.array())
                }
                check(rate > 0) { "No audio decoded" }
            }
            done = true
            return target to if (l16) "audio/L16;rate=$rate;channels=2" else "audio/wav"
        } finally {
            runCatching { codec?.stop() }
            codec?.release()
            extractor.release()
            processors.forEach { runCatching { it.reset() } }
            if (!done) target.delete()
        }
    }
}
