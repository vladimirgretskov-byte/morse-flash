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

MAP = {'A': '.-', 'B': '-...', 'C': '-.-.', 'D': '-..', 'E': '.', 'F': '..-.', 'G': '--.',
       'H': '....', 'I': '..', 'J': '.---', 'K': '-.-', 'L': '.-..', 'M': '--', 'N': '-.',
       'O': '---', 'P': '.--.', 'Q': '--.-', 'R': '.-.', 'S': '...', 'T': '-', 'U': '..-',
       'V': '...-', 'W': '.--', 'X': '-..-', 'Y': '-.--', 'Z': '--..',
       '0': '-----', '1': '.----', '2': '..---', '3': '...--', '4': '....-', '5': '.....',
       '6': '-....', '7': '--...', '8': '---..', '9': '----.'}
REV = {}
for k, v in MAP.items():
    REV[v] = k


def morse_to_text(m):
    return ''.join(' ' if t == '/' else REV.get(t, '?') for t in m.split())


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

    def text(self):
        return morse_to_text(''.join(self.buf).strip())


def timeline(msg, unit):
    ev = []
    for ch in msg.upper():
        if ch == ' ':
            ev += [(0, 7 * unit), (0, 0)]
            continue
        code = MAP.get(ch)
        if not code:
            continue
        for i, s in enumerate(code):
            ev.append((unit if s == '.' else 3 * unit,
                       3 * unit if i == len(code) - 1 else unit))
    return ev


def run(msg, unit=200, fps=30, noise=8.0, amp=190.0, trials=20, show=False):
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
        got = eng.text()
        if show:
            print('   raw:', ''.join(eng.buf).strip(), '->', repr(got))
        ok += (got == exp)
    return ok, trials


if __name__ == '__main__':
    random.seed(7)
    bad = 0
    for msg in ['SOS', 'HELLO WORLD', '123 456', 'MICHAEL', 'A B', 'STOP NOW', 'E', 'T']:
        for unit in (100, 150, 200, 300):
            for noise in (2.0, 10.0):
                ok, n = run(msg, unit=unit, noise=noise, trials=10)
                if ok < n:
                    bad += n - ok
                    print(f'FAIL {msg:12s} unit={unit} noise={noise}: {ok}/{n}')
    print('всего ошибок:', bad)
    run('MICHAEL', unit=200, show=True, trials=1)
