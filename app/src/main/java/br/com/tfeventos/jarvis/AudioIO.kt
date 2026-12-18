package br.com.tfeventos.jarvis

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.NoiseSuppressor
import android.os.Process
import android.os.SystemClock
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

/** Microfone em 16 kHz, entregando blocos de 80 ms (1280 amostras). */
class Mic(private val onFrame: (ShortArray) -> Unit, private val onError: (String) -> Unit) {
    @Volatile
    private var running = false
    private var thread: Thread? = null
    private var record: AudioRecord? = null
    private val effects = mutableListOf<AudioEffect>()

    @SuppressLint("MissingPermission")
    @Synchronized
    fun start(source: Int) {
        stop()
        val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = try {
            AudioRecord(source, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, FRAME * 2 * 6))
        } catch (e: Exception) {
            onError("Não consegui abrir o microfone: ${e.message}")
            return
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            onError("O microfone está ocupado por outro app.")
            return
        }
        if (source == MediaRecorder.AudioSource.VOICE_COMMUNICATION) {
            val id = rec.audioSessionId
            try {
                if (AcousticEchoCanceler.isAvailable()) {
                    AcousticEchoCanceler.create(id)?.let { it.setEnabled(true); effects.add(it) }
                }
                if (NoiseSuppressor.isAvailable()) {
                    NoiseSuppressor.create(id)?.let { it.setEnabled(true); effects.add(it) }
                }
            } catch (e: Exception) {
                // alguns aparelhos não têm esses efeitos; segue sem eles
            }
        }
        try {
            rec.startRecording()
        } catch (e: Exception) {
            rec.release()
            releaseEffects()
            onError("Falha ao ligar o microfone: ${e.message}")
            return
        }
        record = rec
        running = true
        thread = Thread({ loop(rec) }, "jarvis-mic").also { it.start() }
    }

    private fun loop(rec: AudioRecord) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val buf = ShortArray(FRAME)
        while (running) {
            var off = 0
            while (off < FRAME && running) {
                val n = rec.read(buf, off, FRAME - off)
                if (n < 0) {
                    if (running) onError("Erro ao ler o microfone (código $n).")
                    running = false
                    break
                }
                off += n
            }
            if (off == FRAME && running) onFrame(buf.copyOf())
        }
    }

    @Synchronized
    fun stop() {
        running = false
        val t = thread
        thread = null
        if (t != null && t != Thread.currentThread()) {
            try {
                t.join(600)
            } catch (e: InterruptedException) {
                // ignora
            }
        }
        record?.let { r ->
            try {
                r.stop()
            } catch (e: Exception) {
                // já estava parado
            }
            r.release()
        }
        record = null
        releaseEffects()
    }

    private fun releaseEffects() {
        for (e in effects) {
            try {
                e.release()
            } catch (ex: Exception) {
                // ignora
            }
        }
        effects.clear()
    }

    companion object {
        const val RATE = 16000
        const val FRAME = 1280

        fun rms(frame: ShortArray): Float {
            var s = 0.0
            for (v in frame) s += v.toDouble() * v
            return sqrt(s / frame.size).toFloat()
        }

        /** Converte o volume em um nível de 0 a 1 para a animação. */
        fun level(rms: Float): Float {
            val db = 20f * log10((rms + 1f) / 32768f)
            return ((db + 60f) / 50f).coerceIn(0f, 1f)
        }
    }
}

/** Toca a voz do Jarvis (PCM 16 bits, 24 kHz) em tempo real, com corte imediato quando ele é interrompido. */
class Player(private val onLevel: (Float) -> Unit, private val onIdle: () -> Unit) {
    private val queue = LinkedBlockingQueue<ByteArray>()

    @Volatile
    private var running = false
    private var track: AudioTrack? = null
    private var thread: Thread? = null
    private var framesWritten = 0L
    private var lastWrite = 0L

    @Volatile
    private var flushRequested = false

    @Volatile
    var isPlaying = false
        private set

    /** Volume da voz (0,1 a 1,0), além do volume do aparelho. */
    @Volatile
    private var gain = 1f

    fun setGain(value: Float) {
        gain = value.coerceIn(0.05f, 1f)
        try {
            track?.setVolume(gain)
        } catch (e: Exception) {
            // ignora
        }
    }

    @Synchronized
    fun start(usage: Int) {
        stop()
        val attrs = AudioAttributes.Builder()
            .setUsage(usage)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val format = AudioFormat.Builder()
            .setSampleRate(RATE)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        val minBuf = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val t = AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(format)
            .setBufferSizeInBytes(maxOf(minBuf * 2, RATE / 5 * 2))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        t.play()
        try {
            t.setVolume(gain)
        } catch (e: Exception) {
            // segue com o volume cheio
        }
        track = t
        framesWritten = 0L
        queue.clear()
        flushRequested = false
        running = true
        thread = Thread({ loop() }, "jarvis-player").also { it.start() }
    }

    fun enqueue(pcm: ByteArray) {
        if (running) queue.offer(pcm)
    }

    /** Para de falar na hora (o usuário falou por cima). */
    fun flush() {
        queue.clear()
        flushRequested = true
    }

    private fun loop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        while (running) {
            val t = track ?: break
            if (flushRequested) {
                flushRequested = false
                queue.clear()
                try {
                    t.pause()
                    t.flush()
                    t.play()
                } catch (e: Exception) {
                    // ignora
                }
                framesWritten = 0L
                if (isPlaying) {
                    isPlaying = false
                    onLevel(0f)
                    onIdle()
                }
            }
            val chunk = try {
                queue.poll(30, TimeUnit.MILLISECONDS)
            } catch (e: InterruptedException) {
                null
            }
            if (chunk == null) {
                if (isPlaying) {
                    val head = t.playbackHeadPosition.toLong() and 0xFFFFFFFFL
                    val drained = head >= framesWritten
                    val stale = SystemClock.elapsedRealtime() - lastWrite > 4000
                    if (drained || stale) {
                        isPlaying = false
                        onLevel(0f)
                        onIdle()
                    }
                }
                continue
            }
            isPlaying = true
            onLevel(levelOf(chunk))
            var off = 0
            while (off < chunk.size && running && !flushRequested) {
                val n = t.write(chunk, off, chunk.size - off)
                if (n <= 0) break
                off += n
            }
            framesWritten += (off / 2).toLong()
            lastWrite = SystemClock.elapsedRealtime()
        }
    }

    @Synchronized
    fun stop() {
        running = false
        queue.clear()
        val th = thread
        thread = null
        if (th != null && th != Thread.currentThread()) {
            try {
                th.join(500)
            } catch (e: InterruptedException) {
                // ignora
            }
        }
        track?.let {
            try {
                it.pause()
                it.flush()
                it.stop()
            } catch (e: Exception) {
                // ignora
            }
            it.release()
        }
        track = null
        isPlaying = false
    }

    private fun levelOf(pcm: ByteArray): Float {
        var s = 0.0
        var n = 0
        var i = 0
        while (i + 1 < pcm.size) {
            val v = ((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xFF)).toShort().toDouble()
            s += v * v
            n++
            i += 8
        }
        if (n == 0) return 0f
        return Mic.level(sqrt(s / n).toFloat())
    }

    companion object {
        const val RATE = 24000
    }
}

/** Sons curtos de aviso (gerados no código, sem arquivos). */
object Chime {
    /** "Estou ouvindo": um toque subindo. */
    fun listen() = play(740.0, 1480.0, 0.16f, 0.22)

    /** "Deu erro": um toque descendo. */
    fun error() = play(520.0, 260.0, 0.24f, 0.2)

    private fun play(from: Double, to: Double, seconds: Float, volume: Double) {
        Thread {
            try {
                val rate = 24000
                val n = (rate * seconds).toInt()
                val pcm = ShortArray(n)
                var phase = 0.0
                for (i in 0 until n) {
                    val p = i.toDouble() / n
                    val f = from * Math.pow(to / from, p)
                    phase += 2.0 * Math.PI * f / rate
                    val attack = minOf(1.0, i / 240.0)
                    val release = minOf(1.0, (n - i) / (n * 0.35))
                    pcm[i] = (sin(phase) * volume * attack * release * 32767.0).toInt().toShort()
                }
                val track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(rate)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(n * 2)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
                track.write(pcm, 0, n)
                track.play()
                Thread.sleep((seconds * 1000).toLong() + 120)
                track.release()
            } catch (e: Exception) {
                // som de aviso é opcional
            }
        }.start()
    }
}
