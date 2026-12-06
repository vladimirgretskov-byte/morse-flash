"""
Симуляция приёмника (порт MorseReceiverEngine) для проверки логики на шумных данных.
Запуск: python tools/sim_receiver.py
"""
import random
from statistics import median

HISTORY, SMOOTH, DEBOUNCE, PEAK_DECAY = 40, 5, 2, 0.9995
# пороги заданы В ЕДИНИЦАХ ИЗМЕРЕННОЙ ТОЧКИ (а не в номинальном unit) —
# иначе разброс измерения длительностей ломает распознавание пауз
DASH_FACTOR, LETTER_GAP, WORD_GAP = 1.7, 2.0, 5.0
WORD_SEP = " / "

# ------------------------------------------------------------------ таблицы

LATIN = {'A': '.-', 'B': '-...', 'C': '-.-.', 'D': '-..', 'E': '.', 'F': '..-.', 'G': '--.',
         'H': '....', 'I': '..', 'J': '.---', 'K': '-.-', 'L': '.-..', 'M': '--', 'N': '-.',
         'O': '---', 'P': '.--.', 'Q': '--.-', 'R': '.-.', 'S': '...', 'T': '-', 'U': '..-',
         'V': '...-', 'W': '.--', 'X': '-..-', 'Y': '-.--', 'Z': '--..'}

# цифры и пунктуация общие для русского и латинского текста
COMMON = {'0': '-----', '1': '.----', '2': '..---', '3': '...--', '4': '....-', '5': '.....',
          '6': '-....', '7': '--...', '8': '---..', '9': '----.',
          '.': '.-.-.-', ',': '--..--', '?': '..--..', '!': '-.-.--', '/': '-..-.',
          '(': '-.--.', ')': '-.--.', '&': '.-...', ':': '---...', ';': '-.-.-.',
          '=': '-...-', '+': '.-.-.', '-': '-....-', '_': '..--.-', '$': '...-..-',
          '@': '.--.-.', "'": '.----.', '"': '.-..-.'}

# русская азбука Морзе (кириллица А-Я + Ё)
CYR = {'А': '.-', 'Б': '-...', 'В': '.--', 'Г': '--.', 'Д': '-..', 'Е': '.', 'Ж': '...-',
       'З': '--..', 'И': '..', 'Й': '.---', 'К': '-.-', 'Л': '.-..', 'М': '--', 'Н': '-.',
       'О': '---', 'П': '.--.', 'Р': '.-.', 'С': '...', 'Т': '-', 'У': '..-', 'Ф': '..-.',
       'Х': '....', 'Ц': '-.-.', 'Ч': '---.', 'Ш': '----', 'Щ': '--.-', 'Ъ': '--.--',
       'Ы': '-.--', 'Ь': '-..-', 'Э': '..-..', 'Ю': '..--', 'Я': '.-.-', 'Ё': '.'}

ALIASES = {'«': '.-..-.', '»': '.-..-.', '—': '-....-', '–': '-....-', '№': '.--.-.'}

MAP = dict(LATIN)
MAP.update(COMMON)


def _reverse(table):
    r = {}
    for k, v in table.items():
        r.setdefault(v, k)
    return r


CYR_REV = _reverse(dict(CYR, **COMMON))
LAT_REV = _reverse(dict(LATIN, **COMMON))


def char_to_code(ch):
    ch = ch.upper()
    if ch in CYR:
        return CYR[ch]
    if ch in LATIN:
        return LATIN[ch]
    if ch in COMMON:
        return COMMON[ch]
    return ALIASES.get(ch)


def candidates(code):
    out = []
    for r in (CYR_REV, LAT_REV):
        c = r.get(code)
        if c and c not in out:
            out.append(c)
    return out


RU_WORDS = {
    'да', 'нет', 'спасибо', 'пожалуйста', 'привет', 'мир', 'помогите', 'помощь', 'погода',
    'хорошо', 'плохо', 'который', 'это', 'что', 'как', 'дело', 'когда', 'где', 'куда',
    'почему', 'я', 'ты', 'он', 'она', 'мы', 'вы', 'они', 'и', 'в', 'на', 'не', 'с', 'к',
    'из', 'у', 'о', 'но', 'а', 'если', 'уже', 'ещё', 'теперь', 'потом', 'сейчас', 'завтра',
    'сегодня', 'вечер', 'утро', 'день', 'ночь', 'дом', 'машина', 'город', 'работа',
    'учёба', 'телефон', 'свет', 'включить', 'выключить', 'жди', 'стоп', 'вперёд', 'назад',
    'лево', 'право', 'тест', 'проверка' }

EN_WORDS = {
    'yes', 'no', 'thanks', 'please', 'hello', 'world', 'help', 'stop', 'start', 'wait',
    'send', 'code', 'test', 'the', 'and', 'you', 'are', 'is', 'not', 'this', 'that',
    'what', 'when', 'where', 'why', 'how', 'good', 'bad', 'now', 'later', 'again', 'over',
    'out', 'in', 'on', 'at', 'to', 'of', 'it', 'we', 'they', 'he', 'she', 'me', 'my', 'hi',
    'ok', 'all', 'sos' }

MAX_COMBOS = 512



def _render(codes, table):
    return ''.join(table.get(c, '?') for c in codes)


def _combos(codes):
    """Все прочтения слова; пустой список, если комбинаций слишком много."""
    acc = ['']
    for code in codes:
        cand = candidates(code)
        if not cand:
            return ['?']
        acc = [pre + c for pre in acc for c in cand]
        if len(acc) > MAX_COMBOS:
            return []
    return acc


UNKNOWN_PENALTY = 10
CYR_LETTERS = set(CYR)
LAT_LETTERS = set(LATIN)


def _in_dict(word, d):
    return word.lower() in d


def _score(text, lang):
    """Балл прочтения: словарь языка сообщения > словарь другого языка > нет '?'."""
    own, other = (RU_WORDS, EN_WORDS) if lang == 'ru' else (EN_WORDS, RU_WORDS)
    letters = CYR_LETTERS if lang == 'ru' else LAT_LETTERS
    s = 0
    if _in_dict(text, own):
        s += 1000
    if _in_dict(text, other):
        s += 100
    s -= UNKNOWN_PENALTY * text.count('?')
    s += sum(1 for ch in text if ch in letters)
    return s


def _decode_auto(codes, lang):
    if not codes:
        return ''
    best, best_score = None, None
    for c in _combos(codes):
        s = _score(c, lang)
        if best_score is None or s > best_score:
            best, best_score = c, s
    if best is not None:
        return best
    return _render(codes, CYR_REV if lang == 'ru' else LAT_REV)


def detect_language(words):
    """Язык всего сообщения: по словам, читающимся однозначно на одном языке."""
    ru_votes = en_votes = 0
    for codes in words:
        combos = _combos(codes)
        if not combos:
            continue
        ru = any(_in_dict(c, RU_WORDS) for c in combos)
        en = any(_in_dict(c, EN_WORDS) for c in combos)
        if ru and not en:
            ru_votes += 1
        if en and not ru:
            en_votes += 1
    if ru_votes != en_votes:
        return 'ru' if ru_votes > en_votes else 'en'
    all_codes = [c for w in words for c in w]
    if all_codes and all(c in CYR_REV for c in all_codes):
        return 'ru'
    return 'en'


def _split_words(m):
    words, cur = [], []
    for t in m.split():
        if t == '/':
            if cur:
                words.append(cur)
                cur = []
        else:
            cur.append(t)
    if cur:
        words.append(cur)
    return words


def morse_to_text(m, mode='ru'):
    words = _split_words(m)
    if not words:
        return ''
    lang = detect_language(words) if mode == 'auto' else mode
    if lang in ('ru', 'en') and mode != 'auto':
        return ' '.join(_render(w, CYR_REV if lang == 'ru' else LAT_REV) for w in words)
    return ' '.join(_decode_auto(w, lang) for w in words)


def percentile(arr, q):
    s = sorted(arr)
    return s[int(q / 100 * (len(s) - 1))]


TIGHT = 1.35


def estimate_unit(pulses, nominal=200, lo=60, hi=1500):
    """Единица = самое маленькое «плотное troйку» импульсов.

    Точки и тире образуют два кластера, differing в ~3 раза. Медиана или
    перцентиль по всем импульсам берёт значение посередине и ломает всё;
    берём же минимальный кластер, внутри которого все три значения близки
    (каждое следующее < предыдущего * TIGHT). Пока кластера нет — 0,
    и движок работает от номинальной скорости.
    """
    s = sorted(p for p in pulses if p > 0)
    clusters = []          # список «плотных troек» ->的代表ное значение
    for i in range(len(s) - 2):
        a, c = s[i], s[i + 2]
        if c < a * TIGHT:
            m = s[i + 1]
            if not clusters or m > clusters[-1] * TIGHT:
                clusters.append(m)
    if not clusters:
        return 0
    low = clusters[0]
    # Низший кластер = точки только если: (а) он один и правдоподобен для
    # выбранной скорости, либо (б) есть вторая, вдвое-втрое длиннее группа.
    # Иначе (например в начале "MM" видны только тире) оценка ставится
    # на тире и потом ломает весь текст.
    if len(clusters) > 1:
        if clusters[-1] < low * 1.8:
            return 0
    elif low > nominal * 1.6 or low < nominal * 0.5:
        return 0
    return low if lo <= low <= hi else 0


class Engine:
    def __init__(self, unit=200, sens=0.14, min_pulse=45, max_sym=2500):
        self.unit, self.sens, self.min_pulse, self.max_sym = unit, sens, min_pulse, max_sym
        self.hist, self.smooth = [], []
        self.on, self.pulse_start, self.last_off, self.dis = False, 0, 0, 0
        self.auto, self.peak, self.buf, self.pulses = 0, 1.0, [], []

    def accept(self, level, now):
        if level <= 0:
            return
        self.smooth.append(level)
        if len(self.smooth) > SMOOTH:
            self.smooth.pop(0)
        f = median(self.smooth)
        self.hist.append(f)
        if len(self.hist) > HISTORY:
            self.hist.pop(0)
        base = percentile(self.hist, 20)
        if f > self.peak:
            self.peak = f
        self.peak = max(base + 1.0, self.peak * PEAK_DECAY)
        thr = base + max(8.0, self.peak * self.sens)

        want = f > thr
        if want != self.on:
            self.dis += 1
            if self.dis >= DEBOUNCE:
                self.dis = 0
                self.on = want
                if self.on:
                    self.pulse_start_gap(now)
                    self.pulse_start = now
                else:
                    self.pulse_end(now)
        else:
            self.dis = 0

        if self.on and now - self.pulse_start > self.max_sym:
            self.on = False

    def pulse_start_gap(self, now):
        if not self.buf or self.last_off == 0:
            return
        unit = self.auto or self.unit
        gap = now - self.last_off
        if gap >= unit * WORD_GAP:
            self.buf.append(WORD_SEP)
        elif gap >= unit * LETTER_GAP:
            self.buf.append(' ')

    def pulse_end(self, now):
        d = now - self.pulse_start
        if d < self.min_pulse:
            return
        self.pulses.append(d)
        if len(self.pulses) > 64:
            self.pulses.pop(0)
        est = estimate_unit(self.pulses, nominal=self.unit)
        if est and abs(est - self.unit) > 15:
            self.auto = est
        unit = self.auto or self.unit
        self.buf.append('.' if d < unit * DASH_FACTOR else '-')
        self.last_off = now

    def text(self, mode='ru'):
        return morse_to_text(''.join(self.buf).strip(), mode)


def timeline(msg, unit):
    ev = []
    for ch in msg.upper():
        if ch.isspace():
            ev += [(0, 7 * unit), (0, 0)]
            continue
        code = char_to_code(ch)
        if not code:
            continue
        for i, s in enumerate(code):
            ev.append((unit if s == '.' else 3 * unit,
                       3 * unit if i == len(code) - 1 else unit))
    return ev


def run(msg, unit=200, fps=30, noise=8.0, amp=190.0, trials=20, show=False, mode='ru'):
    ok = 0
    for _ in range(trials):
        eng = Engine(unit)
        t, frame = 0, 1000 // fps
        # разминка: камера смотрит в тёмную комнату, фон должен успеть Established
        for _ in range(15):
            eng.accept(max(0, 14 + random.gauss(0, noise)), t)
            t += frame
        for on_ms, off_ms in timeline(msg, unit):
            lvl = 14 + random.gauss(0, noise)
            if on_ms > 0:
                # импульс: несколько кадров со светом
                left = on_ms
                while left > 0:
                    eng.accept(max(0, lvl + amp), t)
                    t += frame
                    left -= frame
                eng.accept(max(0, lvl), t)
                t += frame
            if off_ms > 0:
                left = off_ms
                while left > 0:
                    eng.accept(max(0, lvl), t)
                    t += frame
                    left -= frame
        # eng.text() — это ТЕКСТ, значит и ожидание должно быть текстом
        exp = ' '.join(msg.upper().split())
        got = eng.text(mode)
        if show:
            print('   raw:', ''.join(eng.buf).strip(), '->', repr(got))
        ok += (got == exp)
    return ok, trials


if __name__ == '__main__':
    random.seed(7)
    bad = 0

    # 1. русская азбука Mode RU
    RU_MSGS = ['ПРИВЕТ', 'СПАСИБО', 'ПОГОДА СЕГОДНЯ ХОРОШЕЯ', 'СОС', 'МИР', 'ДОМ',
               'А Б В Г Д', '123 456', 'ЧТО НУЖНО ЗНАТЬ']
    for msg in RU_MSGS:
        for unit in (100, 150, 200, 300):
            for noise in (2.0, 10.0):
                ok, n = run(msg, unit=unit, noise=noise, trials=10, mode='ru')
                if ok < n:
                    bad += n - ok
                    print(f'FAIL RU {msg:24s} unit={unit} noise={noise}: {ok}/{n}')

    # 2. латиница Mode EN
    for msg in ['SOS', 'HELLO WORLD', '123 456', 'MICHAEL', 'A B', 'STOP NOW', 'E', 'T']:
        for unit in (100, 150, 200, 300):
            for noise in (2.0, 10.0):
                ok, n = run(msg, unit=unit, noise=noise, trials=10, mode='en')
                if ok < n:
                    bad += n - ok
                    print(f'FAIL EN {msg:12s} unit={unit} noise={noise}: {ok}/{n}')

    # 3. автоопределение языка на осмысленных фразах
    AUTO_CASES = [('ПРИВЕТ МИР', 'ПРИВЕТ МИР'), ('HELP ME', 'HELP ME'), ('STOP NOW', 'STOP NOW'),
                  ('SOS', 'SOS'), ('ЧТО ТУТ', 'ЧТО ТУТ'), ('123 456', '123 456'),
                  ('ПРИВЕТ HELP', 'ПРИВЕТ HELP'), ('HELP ПРИВЕТ', 'HELP ПРИВЕТ')]
    for msg, expected in AUTO_CASES:
        ok, n = run(msg, unit=200, noise=4.0, trials=10, mode='auto')
        good = ok == n
        if not good:
            bad += n - ok
        print(f"{'OK  ' if good else 'FAIL'} AUTO {msg:14s} -> {ok}/{n} (ожидалось {expected!r})")

    print('всего ошибок:', bad)
    run('ПРИВЕТ МИР', unit=200, show=True, trials=1)
    run('SOS HELP', unit=200, show=True, trials=1, mode='auto')
