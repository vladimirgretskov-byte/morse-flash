package ru.morseflash.light.rx

import ru.morseflash.light.core.MorseCodec
import java.util.ArrayDeque
import kotlin.math.abs

/**
 * Конечный автомат, разбирающий последовательность уровней яркости в азбуку Морзе.
 *
 * Вход — яркость кадра (0..255). Выход — morze-строка и текст.
 * Логика:
 *  1) медианный фильтр (3..5 кадров) — подавляет одиночные всплески шума;
 *  2) адаптивное базовое значение — медиана последних N кадров (уровень "тёмного" фона);
 *  3) гистерезис + подавление дребезга: состояние меняется только если N кадров подряд
 *     превысили порог (точка = базовый уровень + sensitivity);
 *  4) длительности: короткий импульс = точка, длинный = тире;
 *     пауза >= 3 unit = граница буквы, >= 7 unit = граница слова.
 */
class MorseReceiverEngine(
    var unitMs: Long = 200L,
    var sensitivity: Float = 0.14f, // доля пиковой яркости (0.05..0.5)
    var minPulseMs: Long = 45L,
    var maxSymbolMs: Long = 2500L,
    /** Таблица разбора: русская, латинская или автоопределение по словарю. */
    var alphabet: MorseCodec.DecodeMode = MorseCodec.DecodeMode.AUTO
) {

    interface Listener {
        fun onMorseChanged(morse: String, text: String)
        fun onStatus(status: String)
    }

    var listener: Listener? = null

    // --- внутреннее состояние ---
    private val history = ArrayDeque<Float>(HISTORY)      // окно для базового уровня
    private val smooth = ArrayDeque<Float>(SMOOTH)        // медианный фильтр

    private var isOn = false
    private var pulseStartMs = 0L
    private var lastOffMs = 0L
    private var disagreeFrames = 0
    private var autoCalibratedUnit = 0L
    private var peakLevel = 1f

    private val morse = StringBuilder()
    private val pulsesMs = ArrayList<Long>(64)

    val receivedMorse: String get() = morse.toString()

    fun reset() {
        history.clear()
        smooth.clear()
        isOn = false
        disagreeFrames = 0
        morse.setLength(0)
        pulsesMs.clear()
        lastOffMs = 0L
        peakLevel = 1f
        listener?.onMorseChanged("", "")
    }

    /**
     * @param level яркость центра кадра 0..255
     * @param nowMs системное время (модальное 1000 мс достаточно)
     */
    fun accept(level: Float, nowMs: Long) {
        if (level <= 0f) return

        // 1) медианная фильтрация
        smooth.addLast(level)
        while (smooth.size > SMOOTH) smooth.removeFirst()
        val filtered = median(smooth)

        // 2) адаптивный фон
        history.addLast(filtered)
        while (history.size > HISTORY) history.removeFirst()
        val baseline = percentile(history, BASE_PERCENTILE)
        if (filtered > peakLevel) peakLevel = filtered

        // медленный «остывающий» пик: порог адаптируется, если свет давно не мигал
        peakLevel = maxOf(baseline + 1f, peakLevel * PEAK_DECAY)
        val threshold = baseline + maxOf(8f, peakLevel * sensitivity)

        // 3) подавление дребезга (2 кадра подряд = ~60-70 мс при 30 fps)
        val wantOn = filtered > threshold
        if (wantOn != isOn) {
            if (++disagreeFrames >= DEBOUNCE_FRAMES) {
                disagreeFrames = 0
                isOn = wantOn
                if (isOn) {
                    onPulseStart(nowMs)
                    pulseStartMs = nowMs
                } else {
                    onPulseEnd(nowMs)
                }
            }
        } else {
            disagreeFrames = 0
        }

        if (isOn && nowMs - pulseStartMs > maxSymbolMs) {
            // "залип" сигнал (кто-то светит постоянно) — сбрасываем
            isOn = false
            listener?.onStatus("сигнал слишком длинный, сброс")
        }
    }

    /**
     * Паузы обрабатываются ОДИН раз — в момент начала нового импульса,
     * иначе пауза между буквами (3 unit) «съедает» паузу между словами (7 unit).
     */
    private fun onPulseStart(nowMs: Long) {
        if (morse.isEmpty() || lastOffMs == 0L) return
        val unit = autoCalibratedUnit.takeIf { it > 0 } ?: unitMs
        val gap = nowMs - lastOffMs
        if (gap >= unit * WORD_GAP_UNITS) {
            morse.append(WORD_SEPARATOR)
        } else if (gap >= unit * LETTER_GAP_UNITS) {
            morse.append(' ')
        }
    }

    private fun onPulseEnd(nowMs: Long) {
        val dur = nowMs - pulseStartMs
        if (dur < minPulseMs) return          // короткая вспышка/шум
        pulsesMs.add(dur)
        if (pulsesMs.size > 64) pulsesMs.removeAt(0)

        // автокалибровка длительности точки по плотному кластеру импульсов
        MorseCodec.estimateUnit(pulsesMs, unitMs).let { est ->
            if (est > 0L && abs(est - unitMs) > 15) {
                autoCalibratedUnit = est
                listener?.onStatus("авто-тайминг: точка ≈ ${est} мс")
            }
        }

        val unit = autoCalibratedUnit.takeIf { it > 0 } ?: unitMs
        val symbol = if (dur < unit * DASH_FACTOR) "." else "-"
        morse.append(symbol)
        lastOffMs = nowMs
        publish()
    }

    /** Вызывается из UI по кнопке «завершить приём» — закрывает слово по последней паузе. */
    fun finalize(nowMs: Long = System.currentTimeMillis()) {
        checkGaps(nowMs)
        publish()
    }

    private fun checkGaps(nowMs: Long) {
        if (morse.isEmpty() || lastOffMs == 0L) return
        val unit = autoCalibratedUnit.takeIf { it > 0 } ?: unitMs
        val gap = nowMs - lastOffMs
        if (gap >= unit * WORD_GAP_UNITS && !morse.endsWith(WORD_SEPARATOR)) {
            morse.append(WORD_SEPARATOR)
        }
    }

    private fun publish() {
        val m = receivedMorse
        listener?.onMorseChanged(m, MorseCodec.morseToText(m, alphabet))
    }

    private fun median(list: Iterable<Float>): Float {
        val arr = list.toMutableList().sorted()
        if (arr.isEmpty()) return 0f
        return arr[arr.size / 2]
    }

    /**
     * Квантиль списка. Для фона берётся НЕ медиана: когда в окне больше
     * световых кадров, чем тёмных, медиана поднимается до уровня сигнала,
     * порог уезжает вверх и длинный импульс обрывается на середине.
     */
    private fun percentile(list: Iterable<Float>, q: Int): Float {
        val arr = list.toMutableList().sorted()
        if (arr.isEmpty()) return 0f
        val idx = (q.coerceIn(0, 100) / 100f * (arr.size - 1)).toInt()
        return arr[idx]
    }

    private companion object {
        const val HISTORY = 40
        const val SMOOTH = 5
        const val DEBOUNCE_FRAMES = 2
        const val BASE_PERCENTILE = 20
        // пороги — в ЕДИНИЦАХ ИЗМЕРЕННОЙ точки (не номинальной скорости):
        // разброс измерения длительностей иначе ломает распознавание пауз
        const val DASH_FACTOR = 1.7f
        const val LETTER_GAP_UNITS = 2.0f
        const val WORD_GAP_UNITS = 5.0f
        const val WORD_SEPARATOR = " / "
        const val PEAK_DECAY = 0.9995f
    }
}
