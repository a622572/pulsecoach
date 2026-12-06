package io.github.a622572.trener;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Силовые: только подсказка перед глазами — упражнение и схема подходов целиком;
 * зелёная кнопка СДЕЛАНО = упражнение выполнено, дальше следующее; СТОП = на сегодня всё. Без таймеров.
 * Список на день — из plan.json. Начинаются, когда бег остановлен (СТОП) или бега в плане нет.
 */
public class Strength {
    static SharedPreferences sp(Context c) { return c.getSharedPreferences("strength", Context.MODE_PRIVATE); }

    static String[][] list(Context c) { return Plan.strength(c); }

    /** -1 = силовых сейчас нет, 0..N-1 = текущее упражнение, N = силовые закончены. */
    static int index(Context c) {
        if (!Plan.isToday(c) || list(c).length == 0) return -1;
        int st = Plan.stage(c);
        if (st < 2 || Plan.asking(c) >= 0) return -1;
        return raw(c);
    }

    /** Сохранённый номер упражнения на сегодня (без проверки этапа). */
    static int raw(Context c) {
        String d = Plan.date(c);
        return d.equals(sp(c).getString("day", "")) ? sp(c).getInt("idx", 0) : 0;
    }

    static void reset(Context c) { sp(c).edit().putString("day", Plan.date(c)).putInt("idx", 0).apply(); }

    /** Долгое нажатие на СДЕЛАНО: шаг назад. */
    static boolean back(Context c) {
        int i = index(c);
        if (i <= 0) return false;
        sp(c).edit().putString("day", Plan.date(c)).putInt("idx", i - 1).apply();
        return true;
    }

    /** Бег остановлен: дальше силовые. */
    static void begin(Context c) { Plan.setRunDone(c); }

    static void log(Context c, String what, String status) {
        try (FileWriter w = new FileWriter(new File(c.getExternalFilesDir(null), "strength_" + Plan.date(c) + ".csv"), true)) {
            w.write(new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()) + "," + what + "," + status + "\n");
        } catch (Exception ignored) {}
    }

    static void done(Context c) {
        int i = index(c); String[][] l = list(c);
        if (i < 0 || i >= l.length) return;
        log(c, l[i][0], "сделано");
        sp(c).edit().putString("day", Plan.date(c)).putInt("idx", i + 1).apply();
    }

    /** СТОП в силовых: досрочно закончить; в журнал — что не сделано. */
    static void finish(Context c) {
        int i = index(c); String[][] l = list(c);
        if (i < 0 || i >= l.length) return;
        for (int k = i; k < l.length; k++) log(c, l[k][0], "не сделано (СТОП)");
        sp(c).edit().putString("day", Plan.date(c)).putInt("idx", l.length).apply();
    }
}
