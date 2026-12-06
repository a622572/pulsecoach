package io.github.a622572.trener;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * План дня: файл plan.json в папке приложения (getExternalFilesDir, кладётся через adb или файловый менеджер), без пересборки.
 * {"date":"YYYY-MM-DD","morning":true,"run":"test|steady|intervals|calib|none","hr_max":190,"zones":[114,133,152,171],
 *  "strength":[["Становая","70 × 6\n80 × 6 × 3"],...]}
 * Части дня по порядку: утренний замер -> бег -> силовые -> день закончен. Прогресс — в настройках по дате плана.
 */
public class Plan {
    static JSONObject j = new JSONObject(); static long mtime = -1;

    static File file(Context c) { return new File(c.getExternalFilesDir(null), "plan.json"); }
    static String today() { return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date()); }

    static synchronized void load(Context c) {
        File f = file(c);
        if (!f.exists()) { j = new JSONObject(); mtime = -1; return; }
        if (f.lastModified() == mtime) return;
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) f.length()]; int p = 0; while (p < b.length) { int k = in.read(b, p, b.length - p); if (k < 0) break; p += k; }
            j = new JSONObject(new String(b, StandardCharsets.UTF_8)); mtime = f.lastModified();
        } catch (Exception e) { j = new JSONObject(); }
    }

    static String date(Context c) { load(c); return j.optString("date", ""); }
    static boolean isToday(Context c) { return today().equals(date(c)); }
    static boolean morning(Context c) { load(c); return j.optBoolean("morning", false); }
    /** Программа бега: 0 тест скоростей, 1 спокойный, 2 интервалы, 3 калибровка, -1 нет бега. */
    static int run(Context c) {
        load(c);
        switch (j.optString("run", "none")) { case "test": return 0; case "steady": return 1; case "intervals": return 2; case "calib": return 3; default: return -1; }
    }

    /** Максимальный пульс ("hr_max", 120–230); по умолчанию 190. */
    static int hrMax(Context c) { load(c); int m = j.optInt("hr_max", 190); return m >= 120 && m <= 230 ? m : 190; }

    /**
     * Границы зон пульса {Z1, Z2, Z3, ZMAX}: явный список "zones" (4 возрастающих числа) или 60/70/80/90 % от hr_max.
     * Зона 1 — от Z1 до Z2, зона 2 — от Z2 до Z3, зона 3 — от Z3 до ZMAX.
     */
    static int[] zones(Context c) {
        load(c);
        JSONArray a = j.optJSONArray("zones");
        if (a != null && a.length() == 4) {
            int[] z = new int[4]; boolean ok = true;
            for (int i = 0; i < 4; i++) { z[i] = a.optInt(i, 0); if (z[i] < 40 || z[i] > 250 || (i > 0 && z[i] <= z[i - 1])) ok = false; }
            if (ok) return z;
        }
        int m = hrMax(c);
        return new int[]{Math.round(m * 0.6f), Math.round(m * 0.7f), Math.round(m * 0.8f), Math.round(m * 0.9f)};
    }

    // настройки бега в plan.json без пересборки
    // "speeds": {"warm":6.5,"steady":8.0,"work":9.5,"rest":6.2,"cool":5.0}, "steady_every_min": 5, "duck": "off|system"
    static float speed(Context c, String part, float def) {
        load(c);
        JSONObject s = j.optJSONObject("speeds");
        if (s == null) return def;
        double v = s.optDouble(part, def);
        return v >= 3 && v <= 13 ? Math.round(v * 10) / 10f : def;   // фразы записаны для 3,0–13,0 шагом 0,1
    }
    /** Сколько повторов работы в интервалах ("work_n", 1–10). */
    static int workN(Context c, int def) { load(c); int n = j.optInt("work_n", def); return n >= 1 && n <= 10 ? n : def; }
    static int steadyEvery(Context c) { load(c); int n = j.optInt("steady_every_min", 5); return n >= 1 && n <= 30 ? n : 5; }
    static String duck(Context c) { load(c); return j.optString("duck", "off"); }
    /** Усиление голоса поверх музыки, мБ (900 = +9 дБ); 0 — без усиления. */
    static int boost(Context c) { load(c); return j.optInt("boost_mb", 900); }
    static String[][] strength(Context c) {
        load(c);
        JSONArray a = j.optJSONArray("strength");
        if (a == null) return new String[0][];
        String[][] r = new String[a.length()][];
        for (int i = 0; i < a.length(); i++) { JSONArray e = a.optJSONArray(i); r[i] = new String[]{e.optString(0), e.optString(1)}; }
        return r;
    }

    static SharedPreferences sp(Context c) { return c.getSharedPreferences("day", Context.MODE_PRIVATE); }
    static boolean morningDone(Context c) { return sp(c).getBoolean("m_" + date(c), false); }
    static void setMorningDone(Context c) { sp(c).edit().putBoolean("m_" + date(c), true).apply(); }
    static boolean runDone(Context c) { return sp(c).getBoolean("r_" + date(c), false); }
    static void setRunDone(Context c) { sp(c).edit().putBoolean("r_" + date(c), true).apply(); }

    static void clearMorning(Context c) { sp(c).edit().putBoolean("m_" + date(c), false).apply(); }
    static void clearRun(Context c) { sp(c).edit().putBoolean("r_" + date(c), false).apply(); }

    // ПОВТОРИТЬ: идём с начала дня, у каждой сделанной части сначала вопрос «повторить?»
    static int askMask(Context c) { return sp(c).getInt("ask_" + date(c), 0); }
    static boolean has(Context c, int s) { return s == 0 ? morning(c) : s == 1 ? run(c) >= 0 : strength(c).length > 0; }
    static boolean done(Context c, int s) { return s == 0 ? morningDone(c) : s == 1 ? runDone(c) : Strength.raw(c) >= strength(c).length; }

    /** Какая часть дня сейчас: 0 замер, 1 бег, 2 силовые, 3 день закончен. Без плана на сегодня — бег по прошлому плану. */
    static int stage(Context c) {
        if (!isToday(c)) return 1;
        int m = askMask(c);
        for (int s = 0; s < 3; s++) if (has(c, s) && (((m >> s) & 1) != 0 || !done(c, s))) return s;
        return 3;
    }

    /** Какую сделанную часть сейчас спрашиваем («уже сделано, повторить?»), -1 — не спрашиваем. */
    static int asking(Context c) {
        if (!isToday(c)) return -1;
        int s = stage(c);
        return s < 3 && ((askMask(c) >> s) & 1) != 0 ? s : -1;
    }

    static void startRepeat(Context c) {
        int m = 0;
        for (int s = 0; s < 3; s++) if (has(c, s) && done(c, s)) m |= 1 << s;
        sp(c).edit().putInt("ask_" + date(c), m).apply();
    }

    /** Ответ на вопрос: again = делаем заново (старые записи остаются), иначе ДАЛЬШЕ. */
    static void answer(Context c, int s, boolean again) {
        sp(c).edit().putInt("ask_" + date(c), askMask(c) & ~(1 << s)).apply();
        if (!again) return;
        if (s == 0) clearMorning(c); else if (s == 1) clearRun(c); else Strength.reset(c);
    }

    /** Сколько утренних замеров уже есть (для «Калибровка n/7»). */
    static int morningCount(Context c) {
        File f = new File(c.getExternalFilesDir(null), "morning.csv");
        if (!f.exists()) return 0;
        try (FileInputStream in = new FileInputStream(f)) {
            int n = 0, ch; while ((ch = in.read()) >= 0) if (ch == '\n') n++; return n;
        } catch (Exception e) { return 0; }
    }
}
