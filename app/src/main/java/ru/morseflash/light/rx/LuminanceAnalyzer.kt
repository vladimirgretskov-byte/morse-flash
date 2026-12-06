package ru.morseflash.light.rx

import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy

/**
 * Анализирует кадры с камеры и превращает их в поток уровней яркости (0..255).
 * Берётся средняя яркость ЦЕНТРАЛЬНОЙ области кадра (50% по каждой оси),
 * чтобы отсечь яркое окружение и засветку по краям.
 */
class LuminanceAnalyzer(
    private val engine: MorseReceiverEngine,
    private val onLevel: (Float) -> Unit = {}
) : ImageAnalysis.Analyzer {

    private var frames = 0

    override fun analyze(image: ImageProxy) {
        try {
            val plane = image.planes.firstOrNull() ?: return
            val buffer = plane.buffer
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride.coerceAtLeast(1)

            val w = image.width
            val h = image.height
            if (w <= 0 || h <= 0) return

            val x0 = w / 4; val x1 = w - w / 4
            val y0 = h / 4; val y1 = h - h / 4

            var sum = 0L
            var count = 0
            // прореживаем в 2 раза по обеим осям — быстрее и не влияет на точность
            var y = y0
            while (y < y1) {
                var rowOffset = y * rowStride + x0 * pixelStride
                var x = x0
                while (x < x1) {
                    val idx = rowOffset + (x - x0) * pixelStride
                    if (idx >= 0 && idx < buffer.limit()) {
                        sum += buffer.get(idx).toInt() and 0xFF
                        count++
                    }
                    x += 2
                }
                y += 2
            }

            if (count == 0) return
            val level = sum.toFloat() / count

            // первые кадры после запуска камеры — автоматическая экспозиция "гуляет"
            frames++
            val now = System.currentTimeMillis()
            if (frames > WARMUP_FRAMES) {
                engine.accept(level, now)
            }
            onLevel(level)
        } catch (_: Exception) {
            // пропуск кадра лучше, чем падение приёмника
        } finally {
            image.close()
        }
    }

    fun resetWarmup() { frames = 0 }

    private companion object {
        const val WARMUP_FRAMES = 8
    }
}
