package br.com.tfeventos.jarvis

import android.content.Context
import org.tensorflow.lite.Interpreter
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Detector offline de "Hey Jarvis", feito com os modelos do openWakeWord:
 * áudio → melspectrograma → embedding de fala → modelo da palavra de ativação.
 * Processa blocos de 80 ms (1280 amostras a 16 kHz), igual à implementação original em Python.
 */
class WakeWord(context: Context) : Closeable {
    private val mel = create(context, "oww/melspectrogram.tflite")
    private val emb = create(context, "oww/embedding_model.tflite")
    private val kw = create(context, "oww/hey_jarvis_v0.1.tflite")

    private val raw = ShortArray(RAW)
    private val melIn = Array(1) { FloatArray(RAW) }
    private val melOut = Array(1) { Array(1) { Array(MEL_FRAMES) { FloatArray(32) } } }
    private val embIn = Array(1) { Array(76) { Array(32) { FloatArray(1) } } }
    private val embOut = Array(1) { Array(1) { Array(1) { FloatArray(96) } } }
    private val kwIn = Array(1) { Array(16) { FloatArray(96) } }
    private val kwOut = Array(1) { FloatArray(1) }

    private val melBuf = ArrayDeque<FloatArray>()
    private val feats = ArrayDeque<FloatArray>()
    private var count = 0

    init {
        mel.resizeInput(0, intArrayOf(1, RAW))
        mel.allocateTensors()
        reset()
    }

    fun reset() {
        raw.fill(0)
        melBuf.clear()
        repeat(76) { melBuf.addLast(FloatArray(32) { 1f }) }
        feats.clear()
        repeat(16) { feats.addLast(FloatArray(96)) }
        count = 0
    }

    /** Recebe 1280 amostras e devolve a certeza (0 a 1) de ter ouvido "Hey Jarvis". */
    fun process(frame: ShortArray): Float {
        // mantém as últimas 480 amostras + o bloco novo (1760 no total)
        System.arraycopy(raw, Mic.FRAME, raw, 0, RAW - Mic.FRAME)
        System.arraycopy(frame, 0, raw, RAW - Mic.FRAME, Mic.FRAME)
        val input = melIn[0]
        for (i in 0 until RAW) input[i] = raw[i].toFloat()
        mel.run(melIn, melOut)
        for (f in melOut[0][0]) {
            melBuf.addLast(FloatArray(32) { j -> f[j] / 10f + 2f })
        }
        while (melBuf.size > 76) melBuf.removeFirst()

        var r = 0
        for (row in melBuf) {
            val dst = embIn[0][r]
            for (j in 0 until 32) dst[j][0] = row[j]
            r++
        }
        emb.run(embIn, embOut)
        feats.addLast(embOut[0][0][0].copyOf())
        while (feats.size > 16) feats.removeFirst()

        var k = 0
        for (fv in feats) {
            System.arraycopy(fv, 0, kwIn[0][k], 0, 96)
            k++
        }
        kw.run(kwIn, kwOut)
        count++
        return if (count < WARMUP) 0f else kwOut[0][0]
    }

    override fun close() {
        mel.close()
        emb.close()
        kw.close()
    }

    companion object {
        private const val RAW = Mic.FRAME + 480
        private const val MEL_FRAMES = 8
        private const val WARMUP = 20

        /**
         * Cria o modelo. O melspectrograma vem com entrada fixa de 1760 amostras (o arquivo original
         * começava com 1 amostra e o Android falhava ao montá-lo). Se o acelerador XNNPACK falhar
         * em algum aparelho, tenta de novo sem ele.
         */
        private fun create(context: Context, name: String): Interpreter {
            return try {
                Interpreter(load(context, name), Interpreter.Options().setNumThreads(1))
            } catch (e: Exception) {
                try {
                    Interpreter(load(context, name), Interpreter.Options().setNumThreads(1).setUseXNNPACK(false))
                } catch (e2: Exception) {
                    throw IllegalStateException("modelo $name: ${e2.message ?: e.message}", e2)
                }
            }
        }

        private fun load(context: Context, name: String): ByteBuffer {
            val bytes = context.assets.open(name).use { it.readBytes() }
            val buffer = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
            buffer.put(bytes)
            buffer.rewind()
            return buffer
        }
    }
}
