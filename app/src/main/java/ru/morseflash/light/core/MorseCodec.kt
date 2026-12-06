package ru.morseflash.light.core

/**
 * Кодирование/декодирование азбуки Морзе (латиница + цифры + базовая пунктуация).
 *
 * Тайминги (стандарт): "точка" = 1 единица (unit), "тире" = 3 unit,
 * пауза между символами внутри слова = 3 unit, между словами = 7 unit.
 */
object MorseCodec {

    /** Символ -> морзе-код */
    val toMorseMap: Map<Char, String> = linkedMapOf(
        'A' to ".-", 'B' to "-...", 'C' to "-.-.", 'D' to "-..", 'E' to ".",
        'F' to "..-.", 'G' to "--.", 'H' to "....", 'I' to "..", 'J' to ".---",
        'K' to "-.-", 'L' to ".-..", 'M' to "--", 'N' to "-.", 'O' to "---",
        'P' to ".--.", 'Q' to "--.-", 'R' to ".-.", 'S' to "...", 'T' to "-",
        'U' to "..-", 'V' to "...-", 'W' to ".--", 'X' to "-..-", 'Y' to "-.--",
        'Z' to "--..",
        '0' to "-----", '1' to ".----", '2' to "..---", '3' to "...--", '4' to "....-",
        '5' to ".....", '6' to "-....", '7' to "--...", '8' to "---..", '9' to "----.",
        '.' to ".-.-.-", ',' to "--..--", '?' to "..--..", '!' to "-.-.--",
        '/' to "-..-.", '(' to "-.--.", ')' to "-.--.", '&' to ".-...",
        ':' to "---...", ';' to "-.-.-.", '=' to "-...-", '+' to ".-.-.",
        '-' to "-....-", '_' to "..--.-", '$' to "...-..-", '@' to ".--.-.",
        '\'' to ".----.", '\"' to ".-..-."
    )

    /** Морзе-код -> символ (первый попавшийся при коллизиях) */
    val fromMorseMap: Map<String, Char> =
        toMorseMap.entries.filter { it.value.isNotBlank() }
            .groupBy({ it.value }, { it.key })
            .mapValues { it.value.first() }

    /** Разделитель слов в morze-строке. */
    const val WORD_SEPARATOR = "/"

    /**
     * Текст -> строка Морзе: "HELLO WORLD" -> ".... . .-.. .-.. --- / .-- --- .-. .-.. -.."
     * Символы, которых нет в таблице, пропускаются.
     */
    fun textToMorse(text: String): String {
        val sb = StringBuilder()
        var pendingWordGap = false
        for (raw in text) {
            val ch = raw.uppercaseChar()
            when {
                ch.isWhitespace() -> if (sb.isNotEmpty()) pendingWordGap = true
                ch == '/' -> {
                    if (sb.isNotEmpty()) pendingWordGap = true
                    sb.append('/')
                }
                else -> {
                    val code = toMorseMap[ch]
                    if (code != null) {
                        if (pendingWordGap && sb.isNotEmpty()) sb.append('/')
                        pendingWordGap = false
                        if (sb.isNotEmpty()) sb.append(' ')
                        sb.append(code)
                    }
                }
            }
        }
        return sb.toString().replace(" /", "/").replace("/ ", "/")
            .replace("//", "/").trim()
    }

    /** Строка Морзе -> текст. Разделитель слов: пробел или '/'. */
    fun morseToText(morse: String): String {
        val sb = StringBuilder()
        for (token in morse.split(Regex("\\s+"))) {
            if (token.isEmpty()) continue
            if (token == WORD_SEPARATOR) {
                sb.append(' ')
                continue
            }
            sb.append(fromMorseMap[token] ?: '?')
        }
        return sb.toString()
    }

    /** Один элемент световой дорожки: сколько мс гореть и сколько мс быть выключенным. */
    data class Signal(val onMs: Long, val offMs: Long)

    /**
     * Текст -> последовательность сигналов вспышки (для передачи).
     */
    fun textToSignals(text: String, unitMs: Long): List<Signal> {
        val out = ArrayList<Signal>()
        for (raw in text) {
            val ch = raw.uppercaseChar()
            when {
                ch.isWhitespace() -> out.add(Signal(0, 7 * unitMs))
                ch == '/' -> out.add(Signal(0, 7 * unitMs))
                else -> {
                    val code = toMorseMap[ch] ?: continue
                    for ((i, s) in code.withIndex()) {
                        val on = if (s == '.') unitMs else 3 * unitMs
                        // после последнего символа — пауза между буквами (3 unit)
                        val off = if (i == code.length - 1) 3 * unitMs else unitMs
                        out.add(Signal(on, off))
                    }
                }
            }
        }
        return out
    }

    /**
     * Оценка длительности "точки" по набору длительностей импульсов.
     *
     * Точки и тире образуют два кластера, различающихся примерно втрое.
     * Медиана/перцентиль по ВСЕМ импульсам берёт значение посередине и
     * ломает распознавание, поэтому ищется самое маленькое «плотное troйку»
     * (каждое следующее значение < предыдущего * TIGHT) и оно же считается точкой.
     *
     * Низший кластер принимается за точку только если:
     *  - кластеров несколько и верхний минимум вдвое длиннее (видны и тире);
     *  - кластер единственный, но правдоподобен для выбранной скорости.
     * Иначе (например в начале "MM" видны только тире) оценка встала бы на
     * тире, и затем все тире читались бы как точки.
     *
     * @return длительность точки в мс или 0, если уверенности нет
     */
    fun estimateUnit(pulsesMs: List<Long>, nominalMs: Long = 200L, tight: Float = 1.35f): Long {
        val s = pulsesMs.filter { it > 0L }.sorted()
        if (s.size < 3) return 0L
        val clusters = ArrayList<Long>()
        for (i in 0 until s.size - 2) {
            val a = s[i].toFloat()
            val c = s[i + 2].toFloat()
            if (c < a * tight) {
                val m = s[i + 1]
                if (clusters.isEmpty() || m > (clusters.last() * tight).toLong()) clusters.add(m)
            }
        }
        val low = clusters.firstOrNull() ?: return 0L
        if (clusters.size > 1) {
            if (clusters.last().toFloat() < low * 1.8f) return 0L
        } else if (low > (nominalMs * 1.6f).toLong() || low < (nominalMs * 0.5f).toLong()) {
            return 0L
        }
        return if (low in 60L..1500L) low else 0L
    }
}
