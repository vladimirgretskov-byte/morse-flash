package ru.morseflash.light.core

/**
 * Кодирование/декодирование азбуки Морзе.
 *
 * Поддерживаются ДВЕ таблицы букв:
 *  - латиница A-Z (международный код ITU);
 *  - кириллица А-Я (русская азбука Морзе).
 * Цифры и пунктуация общие для обеих таблиц.
 *
 * ТАЙМИНГИ (стандарт): точка = 1 unit, тире = 3 unit,
 * пауза между символами внутри слова = 3 unit, между словами = 7 unit.
 *
 * КОДИРОВАНИЕ: таблица выбирается автоматически по письменности символа —
 * кириллица идёт в русскую таблицу, латиница и цифры в общую. Смешанный текст
 * ("привет HELLO 42") кодируется корректно, переключатель не нужен.
 *
 * ДЕКОДИРОВАНИЕ: 25 из 32 русских кодов совпадают с латинскими (В = .-- — это
 * и русская В, и латинская W; Щ = --.- — и Щ, и Q). Поэтому приёмнику нужен
 * режим таблицы — см. [DecodeMode].
 */
object MorseCodec {

    // ------------------------------------------------------------------ таблицы

    /** Латиница + цифры + пунктуация (ITU). */
    val latinMap: Map<Char, String> = linkedMapOf(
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
        '\'' to ".----.", '"' to ".-..-."
    )

    /** Цифры и пунктуация — одинаковы для русского и латинского текста. */
    val commonMap: Map<Char, String> = latinMap.filterKeys { !it.isLetter() }

    /** Кириллица А-Я + Ё (русская азбука Морзе). */
    val cyrillicMap: Map<Char, String> = linkedMapOf(
        'А' to ".-",   'Б' to "-...", 'В' to ".--",  'Г' to "--.",
        'Д' to "-..",  'Е' to ".",    'Ж' to "...-", 'З' to "--..",
        'И' to "..",   'Й' to ".---", 'К' to "-.-",  'Л' to ".-..",
        'М' to "--",   'Н' to "-.",   'О' to "---",  'П' to ".--.",
        'Р' to ".-.",  'С' to "...",  'Т' to "-",    'У' to "..-",
        'Ф' to "..-.", 'Х' to "....", 'Ц' to "-.-.", 'Ч' to "---.",
        'Ш' to "----", 'Щ' to "--.-", 'Ъ' to "--.--", 'Ы' to "-.--",
        'Ь' to "-..-", 'Э' to "..-..", 'Ю' to "..--", 'Я' to ".-.-",
        // у Ё в русской телеграфии отдельного кода нет — передаётся как Е
        'Ё' to "."
    )

    /** Символы без собственного кода, но с разумной заменой. */
    val aliases: Map<Char, String> = mapOf(
        '«' to ".-..-.",   // «ёлочки» -> двойная кавычка
        '»' to ".-..-.",
        '—' to "-....-",   // длинное тире -> дефис
        '–' to "-....-",
        '№' to ".--.-."    // № -> @
    )

    /** Обратная таблица: код -> кириллица (плюс общие символы). */
    val cyrillicReverse: Map<String, Char> = reverseOf(cyrillicMap + commonMap)

    /** Обратная таблица: код -> латиница (плюс общие символы). */
    val latinReverse: Map<String, Char> = reverseOf(latinMap)

    /** Старое имя для обратной латинской таблицы. */
    val fromMorseMap: Map<String, Char> get() = latinReverse

    /** Разделитель слов в morze-строке. */
    const val WORD_SEPARATOR = "/"

    /** Режим разбора принятой азбуки Морзе. */
    enum class DecodeMode {
        /** Только кириллица. */
        RU,

        /** Только латиница. */
        EN,

        /** Язык определяется по всему сообщению (см. [detectLanguage]). */
        AUTO
    }

    /** Письменность, выбранная для разбора сообщения. */
    enum class Language { RU, EN }

    // ------------------------------------------------------------------ кодирование

    /** Символ -> морзе-код по его письменности; null, если символ не передаётся. */
    fun charToCode(raw: Char): String? {
        val ch = normalize(raw)
        cyrillicMap[ch]?.let { return it }
        latinMap[ch]?.let { return it }
        return aliases[ch]
    }

    /** Пробелы нормализуются, регистр — в верхний (для кириллицы и латиницы). */
    private fun normalize(raw: Char): Char =
        if (raw.isWhitespace()) ' ' else raw.uppercaseChar()

    /**
     * Текст -> строка Морзе.
     * "ПРИВЕТ" -> ".--. .-. .. ...- . -"
     * Символы без кода пропускаются (см. [unsupported]).
     */
    fun textToMorse(text: String): String {
        val tokens = ArrayList<String>(text.length)
        var pendingWordGap = false
        for (raw in text) {
            val ch = normalize(raw)
            when {
                ch == ' ' -> if (tokens.isNotEmpty()) pendingWordGap = true
                ch == '/' -> {
                    if (tokens.isNotEmpty()) pendingWordGap = true
                    tokens.add(WORD_SEPARATOR)
                }
                else -> {
                    val code = charToCode(ch) ?: continue
                    if (pendingWordGap) {
                        tokens.add(WORD_SEPARATOR)
                        pendingWordGap = false
                    }
                    tokens.add(code)
                }
            }
        }
        return tokens.joinToString(" ")
    }

    /**
     * Символы, которых нет ни в одной таблице: на них стоит показать
     * пользователю, иначе часть сообщения молча потеряется.
     */
    fun unsupported(text: String): String = normalizeAll(text)
        .filter { it != ' ' && it != '/' && charToCode(it) == null }
        .toList()
        .distinct()
        .joinToString("")

    private fun normalizeAll(text: String) = String(text.map { normalize(it) }.toCharArray())

    // ------------------------------------------------------------------ декодирование

    /** Все символы, которые может означать этот код (кириллица и латиница). */
    fun candidates(code: String): List<Char> {
        val out = LinkedHashSet<Char>()
        cyrillicReverse[code]?.let { out.add(it) }
        latinReverse[code]?.let { out.add(it) }
        return out.toList()
    }

    /**
     * Строка Морзе -> текст в выбранной таблице.
     * Коды в строке разделены пробелом, слова — [WORD_SEPARATOR].
     */
    fun morseToText(morse: String, mode: DecodeMode = DecodeMode.RU): String {
        val words = splitWords(morse)
        if (words.isEmpty()) return ""
        val lang = when (mode) {
            DecodeMode.RU -> Language.RU
            DecodeMode.EN -> Language.EN
            DecodeMode.AUTO -> detectLanguage(words)
        }
        return words.joinToString(" ") { codes ->
            if (mode == DecodeMode.AUTO) decodeAuto(codes, lang)
            else render(codes, reverseFor(lang))
        }
    }

    /**
     * Язык ВСЕГО сообщения (для режима AUTO).
     *
     * Определяется по словам, которые однозначно читаются только на одном языке:
     * "HELP" кодами .... .--. .--. по-русски дало бы бессмыслицу «ХЕЕ», по-английски
     * — слово из словаря, значит голос EN. Голоса слов сравниваются, при равенстве
     * сообщение читается в языке, у которого все коды есть и в кириллической таблице
     * (это русский по умолчанию для данного приложения).
     *
     * Язык нужен, чтобы смешанное сообщение не «перескакивало» между письменностями:
     * если в сообщении одно русское слово, остальное читается так же.
     */
    fun detectLanguage(morse: String): Language = detectLanguage(splitWords(morse))

    /** Язык сообщения по уже разбитым на слова кодам. */
    fun detectLanguage(words: List<List<String>>): Language {
        var ruVotes = 0
        var enVotes = 0
        for (codes in words) {
            val combos = combinations(codes)
            if (combos.isEmpty()) continue
            val ru = combos.any { inDictionary(it, MorseWords.RU) }
            val en = combos.any { inDictionary(it, MorseWords.EN) }
            if (ru && !en) ruVotes++
            if (en && !ru) enVotes++
        }
        if (ruVotes != enVotes) return if (ruVotes > enVotes) Language.RU else Language.EN
        // однозначных слов нет — считаем сообщению русским, если все его коды
        // существуют в кириллической таблице
        val all = words.flatten()
        return if (all.isNotEmpty() && all.all { it in cyrillicReverse }) Language.RU else Language.EN
    }

    private fun inDictionary(word: String, dict: Set<String>): Boolean =
        dict.contains(word.lowercase())

    /** Разбивает morze-строку на слова: каждое слово — список кодов. */
    private fun splitWords(morse: String): List<List<String>> {
        val words = ArrayList<List<String>>()
        var cur = ArrayList<String>()
        for (t in morse.split(WHITESPACE)) {
            if (t.isEmpty()) continue
            if (t == WORD_SEPARATOR) {
                if (cur.isNotEmpty()) words.add(cur)
                cur = ArrayList()
            } else {
                cur.add(t)
            }
        }
        if (cur.isNotEmpty()) words.add(cur)
        return words
    }

    /**
     * Одно слово (список кодов) -> текст.
     *
     * Перебираются прочтения, и берётся лучшее: сначала то, что стоит в словаре
     * языка сообщения, затем прочтение без «битых» символов, затем словарь
     * другого языка. Так незнакомое слово в русском сообщении всё равно читается
     * латиницей, если его коды там существуют, а в кириллице — нет.
     */
    private fun decodeAuto(codes: List<String>, lang: Language): String {
        if (codes.isEmpty()) return ""
        var best: String? = null
        var bestScore = Int.MIN_VALUE
        for (c in combinations(codes)) {
            val s = score(c, lang)
            if (s > bestScore) {
                bestScore = s
                best = c
            }
        }
        // слишком длинное слово (комбинаций больше лимита) — читаем таблицей языка
        if (best != null) return best
        return render(codes, reverseFor(lang))
    }

    private fun reverseFor(lang: Language): Map<String, Char> =
        if (lang == Language.RU) cyrillicReverse else latinReverse

    private fun render(codes: List<String>, reverse: Map<String, Char>): String =
        codes.joinToString("") { reverse[it]?.toString() ?: "?" }

    /** Все варианты прочтения слова; пустой список, если комбинаций слишком много. */
    private fun combinations(codes: List<String>): List<String> {
        var acc = listOf("")
        for (code in codes) {
            val cand = candidates(code)
            if (cand.isEmpty()) return listOf("?")
            val next = ArrayList<String>(acc.size * cand.size)
            for (prefix in acc) for (c in cand) next.add(prefix + c)
            if (next.size > MAX_COMBOS) return emptyList()
            acc = next
        }
        return acc
    }

    /**
     * Балл правдоподобия прочтения слова.
     *
     * 1000 — слово есть в словаре языка сообщения;
     *  100 — слово есть в словаре другого языка (спасает смешанные сообщения);
     *   -10 — за каждый символ, которого нет в выбранной таблице;
     *   +1 — за каждый символ, который есть в таблице языка сообщения
     *          (маленький перевес при равенстве всего остального).
     */
    private fun score(text: String, lang: Language): Int {
        val own = if (lang == Language.RU) MorseWords.RU else MorseWords.EN
        val other = if (lang == Language.RU) MorseWords.EN else MorseWords.RU
        val letters = if (lang == Language.RU) cyrillicLetters else latinLetters
        var s = 0
        if (inDictionary(text, own)) s += 1000
        if (inDictionary(text, other)) s += 100
        s -= UNKNOWN_PENALTY * text.count { it == '?' }
        s += text.count { it in letters }
        return s
    }

    private fun reverseOf(map: Map<Char, String>): Map<String, Char> {
        val m = LinkedHashMap<String, Char>()
        for ((ch, code) in map) if (!m.containsKey(code)) m[code] = ch
        return m
    }

    /** Символ для теста/отладки: код буквы или пустая строка, если кода нет. */
    fun table(ch: Char): String = charToCode(ch.uppercaseChar()) ?: ""

    // ------------------------------------------------------------------ тайминги

    /** Один импульс: длительность вспышки и пауза после неё. */
    data class Signal(val onMs: Long, val offMs: Long)

    /**
     * Текст -> последовательность вспышек.
     * Точка = 1 unit, тире = 3 unit, пауза внутри слова = 1 unit,
     * между буквами = 3 unit, между словами = 7 unit.
     */
    fun textToSignals(text: String, unitMs: Long): List<Signal> {
        val out = ArrayList<Signal>(text.length * 4)
        var inWord = false
        for (raw in text) {
            val ch = normalize(raw)
            when {
                ch == ' ' || ch == '/' -> inWord = false
                else -> {
                    val code = charToCode(ch) ?: continue
                    if (!inWord) {
                        out.add(Signal(0L, unitMs * WORD_GAP_UNITS))
                        inWord = true
                    }
                    for ((i, sym) in code.withIndex()) {
                        val on = unitMs * if (sym == '.') 1L else DASH_UNITS
                        val off = unitMs * if (i == code.length - 1) LETTER_GAP_UNITS else 1L
                        out.add(Signal(on, off))
                    }
                }
            }
        }
        return out
    }

    /**
     * Оценка длительности точки по принятым импульсам.
     *
     * Точки и тире образуют два кластера, отличающихся примерно втрое. Медиана
     * по всем импульсам берёт значение посередине и ломает разбор, поэтому
     * ищется самый нижний «плотный troйк» значений. 0 означает «оценки нет,
     * работаем от номинальной скорости».
     */
    fun estimateUnit(pulsesMs: List<Long>, nominalMs: Long): Long {
        val s = pulsesMs.filter { it > 0 }.sorted()
        if (s.size < 3) return 0L
        val clusters = ArrayList<Long>(4)
        for (i in 0 until s.size - 2) {
            val a = s[i]
            val c = s[i + 2]
            if (c < a * TIGHT_RATIO) {
                val m = s[i + 1]
                if (clusters.isEmpty() || m > clusters.last() * TIGHT_RATIO) clusters.add(m)
            }
        }
        if (clusters.isEmpty()) return 0L
        val low = clusters[0]
        if (clusters.size > 1) {
            // две группы почти одинаковой длины — это не точка и не тире, а мусор
            if (clusters.last() < low * SECOND_CLUSTER_MIN_RATIO) return 0L
        } else if (low > nominalMs * 1.6 || low < nominalMs * 0.5) {
            return 0L
        }
        return if (low in MIN_UNIT..MAX_UNIT) low else 0L
    }

    private val WHITESPACE = Regex("\\s+")
    private const val MAX_COMBOS = 512
    private const val UNKNOWN_PENALTY = 10
    private val cyrillicLetters = cyrillicMap.keys.toSet()
    private val latinLetters = latinMap.keys.toSet()
    private const val DASH_UNITS = 3L
    private const val LETTER_GAP_UNITS = 3L
    private const val WORD_GAP_UNITS = 7L
    private const val TIGHT_RATIO = 1.35f
    private const val SECOND_CLUSTER_MIN_RATIO = 1.8f
    private const val MIN_UNIT = 60L
    private const val MAX_UNIT = 1500L
}
