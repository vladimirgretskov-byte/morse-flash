package ru.morseflash.light.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Проверка русского языка: кодирование кириллицы, обратный разбор
 * и выбор таблицы там, где коды совпадают у русского и латинского алфавитов.
 */
class MorseCodecTest {

    private fun norm(s: String) = s.uppercase().replace(Regex("\\s+"), " ").trim()

    @Test
    fun russianEncodesToMorse() {
        // П .--.  Р .-.  И ..  В .--  Е .  Т -
        assertEquals(".--. .-. .. .-- . -", MorseCodec.textToMorse("ПРИВЕТ"))
        // М --  О ---  Р .-.  З --..  Е .
        assertEquals("-- --- .-. --.. .", MorseCodec.textToMorse("МОРЗЕ"))
    }

    @Test
    fun russianRoundTrip() {
        val messages = listOf(
            "ПРИВЕТ", "МИР", "СПАСИБО", "ЭТО ТЕСТ", "СОС", "123 456",
            "ДА НЕТ", "ХОРОШО ПОКА", "А Б В Г Д", "ПОГОДА"
        )
        for (msg in messages) {
            val back = MorseCodec.morseToText(MorseCodec.textToMorse(msg), MorseCodec.DecodeMode.RU)
            assertEquals(msg, norm(msg), norm(back))
        }
    }

    @Test
    fun allCyrillicLettersEncodeAndDecode() {
        val letters = "АБВГДЕЖЗИЙКЛМНОПРСТУФХЦЧШЩЪЫЬЭЮЯ"
        for (ch in letters) {
            val code = MorseCodec.table(ch)
            assertTrue("пустой код для $ch", code.isNotEmpty())
            assertEquals(ch.toString(), MorseCodec.morseToText(code, MorseCodec.DecodeMode.RU))
        }
        assertEquals(33, letters.length + 1) // 32 буквы + Ё
    }

    @Test
    fun englishStillWorks() {
        for (msg in listOf("HELLO WORLD", "SOS", "MICHAEL", "STOP NOW", "123 456")) {
            assertEquals(norm(msg), MorseCodec.morseToText(MorseCodec.textToMorse(msg), MorseCodec.DecodeMode.EN))
        }
    }

    @Test
    fun mixedScriptUsesBothTables() {
        // письменность символа однозначно выбирает таблицу, поэтому смешанный ввод корректен
        val morse = MorseCodec.textToMorse("СОС SOS")
        assertTrue(morse.contains(MorseCodec.table('С')))
        assertTrue(morse.contains(MorseCodec.table('S')))
        // первое слово «СОС» (3 кода), затем разделитель слов, затем «SOS»
        assertEquals("... --- ...", morse.split(" ").drop(4).joinToString(" "))
    }

    @Test
    fun yoIsSentAsIo() {
        assertEquals(MorseCodec.table('Е'), MorseCodec.table('Ё'))
    }

    @Test
    fun quotesAndDashHaveCodes() {
        assertEquals(MorseCodec.table('"'), MorseCodec.table('«'))
        assertEquals(MorseCodec.table('"'), MorseCodec.table('»'))
        assertEquals(MorseCodec.table('-'), MorseCodec.table('—'))
    }

    @Test
    fun ambiguousCodeDependsOnTable() {
        val code = MorseCodec.table('В')          // .-- — русская В и латинская W
        assertEquals(".--", code)
        assertEquals("В", MorseCodec.morseToText(code, MorseCodec.DecodeMode.RU))
        assertEquals("W", MorseCodec.morseToText(code, MorseCodec.DecodeMode.EN))
        assertEquals("Щ", MorseCodec.morseToText(MorseCodec.table('Щ'), MorseCodec.DecodeMode.RU))
        assertEquals("Q", MorseCodec.morseToText(MorseCodec.table('Щ'), MorseCodec.DecodeMode.EN))
    }

    @Test
    fun autoChoosesRussianForRussianWords() {
        assertEquals("МИР", MorseCodec.morseToText(MorseCodec.textToMorse("МИР"), MorseCodec.DecodeMode.AUTO))
        assertEquals("СПАСИБО", MorseCodec.morseToText(MorseCodec.textToMorse("СПАСИБО"), MorseCodec.DecodeMode.AUTO))
    }

    @Test
    fun autoChoosesEnglishForEnglishWords() {
        assertEquals("HELLO", MorseCodec.morseToText(MorseCodec.textToMorse("HELLO"), MorseCodec.DecodeMode.AUTO))
        assertEquals("WORLD", MorseCodec.morseToText(MorseCodec.textToMorse("WORLD"), MorseCodec.DecodeMode.AUTO))
    }

    @Test
    fun autoFallsBackToRussianForUnknownWord() {
        // слова нет ни в одном словаре — берётся русский вариант
        assertEquals("ЖУК", MorseCodec.morseToText(MorseCodec.textToMorse("ЖУК"), MorseCodec.DecodeMode.AUTO))
    }

    @Test
    fun autoDetectsLanguageOfWholeMessage() {
        val auto = { t: String -> MorseCodec.morseToText(MorseCodec.textToMorse(t), MorseCodec.DecodeMode.AUTO) }
        assertEquals("HELP ME", auto("HELP ME"))
        assertEquals("STOP NOW", auto("STOP NOW"))
        assertEquals("THE END", auto("THE END"))
        assertEquals("ПРИВЕТ МИР", auto("ПРИВЕТ МИР"))
        assertEquals("ЧТО ТУТ ПРОИСХОДИТ", auto("ЧТО ТУТ ПРОИСХОДИТ"))
    }

    @Test
    fun autoKeepsForeignWordsReadable() {
        // язык сообщения один, но слово из другого словаря читается в своём языке,
        // а не разваливается в бессмыслицу
        val auto = { t: String -> MorseCodec.morseToText(MorseCodec.textToMorse(t), MorseCodec.DecodeMode.AUTO) }
        assertEquals("ПРИВЕТ HELP", auto("ПРИВЕТ HELP"))
        assertEquals("HELP ПРИВЕТ", auto("HELP ПРИВЕТ"))
        assertEquals("SOS", auto("SOS"))
    }

    @Test
    fun autoLanguageIsStableForDigits() {
        // цифрам язык не мешает: они одинаковы в обеих таблицах
        assertEquals("123 456", MorseCodec.morseToText(MorseCodec.textToMorse("123 456"), MorseCodec.DecodeMode.AUTO))
        assertEquals(MorseCodec.Language.RU, MorseCodec.detectLanguage(MorseCodec.textToMorse("123 456")))
    }

    @Test
    fun longUnknownWordStillDecodes() {
        // перебор ограничен 512 комбинациями: слово длиннее лимита не должно
        // превращаться в «?????», а читаться таблицей языка
        val text = MorseCodec.textToMorse("АБВГДЕЖЗИКЛМН")
        val back = MorseCodec.morseToText(text, MorseCodec.DecodeMode.RU)
        assertEquals("АБВГДЕЖЗИКЛМН", back)
        val auto = MorseCodec.morseToText(text, MorseCodec.DecodeMode.AUTO)
        assertTrue("AUTO потерял слово: $auto", auto.count { it == '?' } <= 2)
    }

    @Test
    fun digitsAreTheSameInBothTables() {
        for (mode in MorseCodec.DecodeMode.entries) {
            assertEquals("123", MorseCodec.morseToText(MorseCodec.textToMorse("123"), mode))
        }
    }

    @Test
    fun wordSeparatorSurvivesRoundTrip() {
        assertEquals("А В", MorseCodec.morseToText(MorseCodec.textToMorse("А   В"), MorseCodec.DecodeMode.RU))
    }

    @Test
    fun unsupportedCharactersAreReported() {
        assertEquals("👍", MorseCodec.unsupported("привет 👍"))
        assertEquals("", MorseCodec.unsupported("привет мир 123 .,- «»—"))
    }

    @Test
    fun signalTimingsFollowStandard() {
        val unit = 200L
        val signals = MorseCodec.textToSignals("А", unit)
        // перед словом — пауза 7 unit; затем А = ".-": точка + пауза 1 unit, тире + пауза 3 unit
        assertEquals(3, signals.size)
        assertEquals(0L, signals.first().onMs)
        assertEquals(7 * unit, signals.first().offMs)
        assertEquals(unit, signals[1].onMs)      // точка
        assertEquals(unit, signals[1].offMs)     // пауза внутри слова
        assertEquals(3 * unit, signals[2].onMs)  // тире
        assertEquals(3 * unit, signals[2].offMs) // пауза между буквами
    }

    @Test
    fun signalCountMatchesMorseLength() {
        val text = "ПРИВЕТ МИР"
        // на каждый символ — один импульс, плюс по одному сигналу-паузе на слово
        val symbols = MorseCodec.textToMorse(text)
            .split(" ").filter { it != MorseCodec.WORD_SEPARATOR }.sumOf { it.length }
        val words = text.split(Regex("\\s+")).count { it.isNotBlank() }
        assertEquals(symbols + words, MorseCodec.textToSignals(text, 100L).size)
    }

    @Test
    fun estimateUnitFindsDotCluster() {
        // кластер точек вокруг 200 мс: медиана самого плотного тройки = 200
        val dots = listOf(198L, 200L, 202L, 205L, 210L)
        val dotsAndDashes = dots + listOf(600L, 610L, 590L, 605L)
        assertEquals(200L, MorseCodec.estimateUnit(dotsAndDashes, 200L))
        // только тире — оценка ненадёжна
        assertEquals(0L, MorseCodec.estimateUnit(listOf(600L, 610L, 590L), 200L))
        // мусор — тоже 0
        assertEquals(0L, MorseCodec.estimateUnit(emptyList(), 200L))
    }
}
