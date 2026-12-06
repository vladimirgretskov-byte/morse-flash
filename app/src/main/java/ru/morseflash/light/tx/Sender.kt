package ru.morseflash.light.tx

import ru.morseflash.light.core.MorseCodec

/**
 * Отправляет текст вспышкой: превращает morze-код в последовательность
 * "вкл/выкл" с правильными паузами.
 *
 * Тайминги (стандарт Морзе):
 *  точка   = 1 unit   (по умолчанию 200 мс)
 *  тире    = 3 unit   (600 мс)
 *  пауза   = 1 unit   (между символами одного слова)
 *  буква   = 3 unit   (пауза между буквами)
 *  слово   = 7 unit   (пауза между словами)
 */
class Sender(
    private val unitMs: Long = 200L,
    private val onSignal: (SignalState) -> Unit = {}
) {

    sealed class SignalState {
        data class Started(val morse: String, val totalMs: Long) : SignalState()
        data class Symbol(val index: Int, val total: Int, val morse: String) : SignalState()
        object Finished : SignalState()
    }

    fun buildTimeline(text: String): List<MorseCodec.Signal> =
        MorseCodec.textToSignals(text, unitMs)

    fun totalDurationMs(text: String): Long =
        buildTimeline(text).sumOf { it.onMs + it.offMs }

    /**
     * Синхронная отправка (вызывается из фонового потока).
     * [torch] — лямбда, включающая/выключающая фонарик.
     * Возвращает false, если отправка была прервана (cancel).
     */
    fun send(text: String, torch: (Boolean) -> Unit, cancel: () -> Boolean): Boolean {
        val timeline = buildTimeline(text)
        val morse = MorseCodec.textToMorse(text)
        onSignal(SignalState.Started(morse, totalDurationMs(text)))

        var i = 0
        for (signal in timeline) {
            if (cancel()) {
                torch(false)
                return false
            }
            if (signal.onMs > 0) {
                torch(true)
                onSignal(SignalState.Symbol(++i, timeline.size, morse))
                if (!sleepOrCancel(signal.onMs, cancel)) {
                    torch(false)
                    return false
                }
            }
            if (signal.offMs > 0) {
                torch(false)
                if (!sleepOrCancel(signal.offMs, cancel)) {
                    torch(false)
                    return false
                }
            }
        }
        torch(false)
        onSignal(SignalState.Finished)
        return true
    }

    /** Короткими порциями, чтобы быстро реагировать на отмену. */
    private fun sleepOrCancel(ms: Long, cancel: () -> Boolean): Boolean {
        var left = ms
        while (left > 0) {
            if (cancel()) return false
            val step = minOf(10L, left)
            try {
                Thread.sleep(step)
            } catch (e: InterruptedException) {
                return false
            }
            left -= step
        }
        return true
    }
}
