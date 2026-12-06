# -*- coding: utf-8 -*-
"""
Таблица голосовых фраз «Тренера» и (по желанию) предзапись их в OGG.

Приложение произносит фразы по ключам (hr_ok, c3, rem_20, n_12, sp_8_5 ...):
  1. если есть файл app/src/main/assets/voice/<ключ>.ogg -- играет его;
  2. иначе говорит синтезатором речи Android (TTS, русский) по тексту из app/src/main/assets/phrases.tsv.

Этот скрипт:
  python make_voice.py                  -- пересоздаёт phrases.tsv (ключ <TAB> текст) из таблицы ниже
  python make_voice.py --audio MODEL    -- дополнительно синтезирует voice/<ключ>.ogg
                                           движком Piper (https://github.com/rhasspy/piper, ставите сами)
                                           и ffmpeg; MODEL -- путь к русской модели .onnx.
                                           Уже существующие файлы пропускаются.
Модели и аудио в репозиторий не входят. Любой другой движок можно подключить, заменив функцию synth().
"""
import argparse
import os
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ASSETS = os.path.join(HERE, "..", "app", "src", "main", "assets")

ONES = ["ноль", "один", "два", "три", "четыре", "пять", "шесть", "семь", "восемь", "девять", "десять", "одиннадцать",
        "двенадцать", "тринадцать", "четырнадцать", "пятнадцать", "шестнадцать", "семнадцать", "восемнадцать", "девятнадцать"]
TENS = ["", "", "двадцать", "тридцать", "сорок", "пятьдесят", "шестьдесят", "семьдесят", "восемьдесят", "девяносто"]


def words(n):
    if n < 20:
        return ONES[n]
    if n < 100:
        return TENS[n // 10] + ("" if n % 10 == 0 else " " + ONES[n % 10])
    if n == 100:
        return "сто"
    return ("сто" if n < 200 else "двести") + ("" if n % 100 == 0 else " " + words(n % 100))


def fem(n):
    w = words(n).split()
    if w[-1] == "один":
        w[-1] = "одна"
    elif w[-1] == "два":
        w[-1] = "две"
    return " ".join(w)


def minut(n):
    if n % 10 == 1 and n % 100 != 11:
        return "минута"
    if 2 <= n % 10 <= 4 and not 12 <= n % 100 <= 14:
        return "минуты"
    return "минут"


def minut_h(n):  # «две с половиной минуты», «пять с половиной минут»
    return "минуты" if (n % 10 in (1, 2, 3, 4) and not 11 <= n % 100 <= 14) else "минут"


def build():
    P = {
        # проверка датчиков, старт, пауза
        "hr_ok": "Датчик пульса подключён.",
        "hr_none": "Датчик пульса не вижу.",
        "foot_ok": "Кроссовок подключён.",
        "foot_none": "Кроссовок не найден, потопай.",
        "foot_lost": "Кроссовок потерялся.",
        "no_hr": "Не вижу пульс. Проверь датчик.",
        "prep": "Приступаем. Подготовка.",
        "go": "Поехали!",
        "pause": "Пауза.",
        "resume": "Продолжаем.",
        "c3": "Три,", "c2": "два,", "c1": "один,",
        # смена этапов
        "work_go": "Работа!", "rest_go": "Отдых!", "cool_go": "Заминка. Молодец!",
        "steady_go": "Основная часть. Зона два.",
        "test_go": "Тест по скоростям. Я называю скорость, ты ставишь.",
        "calib_go": "Калибровка. Я называю скорость, ты ставишь.",
        "set": "Ставь",
        # подсказки по пульсу
        "ease1": "Сбавь, выше зоны один.",
        "push": "Поднажми! Вышел из зоны три.",
        "ease": "Сбавь чуть-чуть, выше зоны три.",
        "push2": "Поднажми, ниже зоны два.",
        "ease2": "Сбавь, выше зоны два.",
        "inzone": "Отлично, ты в зоне, держи.",
        # утренний замер
        "m_lie": "Утренний замер. Ложись.",
        "m_go": "Замер пошёл. Лежи спокойно, дыши как обычно.",
        "m2": "Две минуты.", "m1": "Минута.",
        "m_done": "Замер готов.",
        "m_skip": "Замер пропускаем.",
        # итог
        "end": "Тренировка закончена. Ты молодец!",
        "stop": "Стоп.",
        "sum": "Время в зонах.", "sz3": "Зона три", "sz2": "зона два", "sz1": "зона один", "min": "минут.",
        # подсказки по времени на смене этапов
        "rem_60": "Осталась минута.", "rem_30": "Осталось тридцать секунд.", "rem_20": "Осталось двадцать секунд.",
        "next_end": "Далее конец тренировки.", "spd": "скорость", "half": "Половина.",
        "nx_warm": "Далее разминка, зона один,", "nx_warm0": "Далее разминка,",
        "nx_steady": "Далее основная часть, зона два,", "nx_work": "Далее работа, зона три,",
        "nx_rest": "Далее отдых, зона один,", "nx_rest0": "Далее отдых,",
        "nx_cool": "Далее заминка, зона один,", "nx_cool0": "Далее заминка,",
        "nx_control": "Далее контрольная ступень,", "nx_last": "Далее последняя ступень,",
        # счёт в работе до трёх минут
        "t30": "Тридцать секунд.", "t60": "Минута.", "t90": "Полторы.", "t120": "Две минуты.", "t150": "Две тридцать.",
    }
    for n in range(0, 221):          # числа для итога по зонам
        P["n_%d" % n] = words(n)
    ORD = ["", "первая", "вторая", "третья", "четвёртая", "пятая", "шестая", "седьмая", "восьмая", "девятая",
           "десятая", "одиннадцатая", "двенадцатая"]
    for i in range(1, 13):
        P["nx_step_%d" % i] = "Далее %s ступень," % ORD[i]
    for n in range(1, 61):
        P["dur_%d" % n] = "%s %s," % (fem(n), minut(n))
        P["cnt_%d" % n] = "%s %s." % (fem(n).capitalize(), minut(n))
        P["left_%d" % n] = ("Осталась %s %s." if n % 10 == 1 and n % 100 != 11 else "Осталось %s %s.") % (fem(n), minut(n))
    for n in range(1, 31):
        P["dur_%dh" % n] = "полторы минуты," if n == 1 else "%s с половиной %s," % (fem(n), minut_h(n))
        P["left_%dh" % n] = "Осталось полторы минуты." if n == 1 else "Осталось %s с половиной %s." % (fem(n), minut_h(n))
    for el in range(180, 601, 30):   # счёт в работе от начала: «три минуты», «три тридцать»
        m, s = divmod(el, 60)
        P["t%d" % el] = ("%s %s." % (fem(m).capitalize(), minut(m))) if s == 0 else "%s тридцать." % fem(m).capitalize()
    for t in range(30, 131):         # скорости 3,0-13,0: «шесть.», «шесть с половиной.», «шесть и два.»
        a, b = divmod(t, 10)
        P["sp_%d_%d" % (a, b)] = words(a) + ("." if b == 0 else " с половиной." if b == 5 else " и %s." % words(b))
    return P


def synth(model, text, wav):
    subprocess.run(["piper", "--model", model, "--output_file", wav], input=text.encode("utf-8"), check=True)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--audio", metavar="MODEL", help="путь к модели Piper (.onnx): записать voice/<ключ>.ogg")
    ap.add_argument("--assets", default=ASSETS, help="папка assets приложения")
    a = ap.parse_args()
    P = build()
    os.makedirs(a.assets, exist_ok=True)
    with open(os.path.join(a.assets, "phrases.tsv"), "w", encoding="utf-8", newline="\n") as f:
        for k, t in P.items():
            f.write("%s\t%s\n" % (k, t))
    print("phrases.tsv:", len(P))
    if a.audio:
        out = os.path.join(a.assets, "voice")
        os.makedirs(out, exist_ok=True)
        tmp = os.path.join(out, "_t.wav")
        for k, t in P.items():
            dst = os.path.join(out, k + ".ogg")
            if os.path.exists(dst):
                continue
            synth(a.audio, t, tmp)
            subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", tmp, "-af", "atempo=1.15",
                            "-c:a", "libvorbis", "-q:a", "8", dst], check=True)
        os.remove(tmp)
        print("ogg готово")


if __name__ == "__main__":
    sys.exit(main())
