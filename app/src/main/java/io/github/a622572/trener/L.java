package io.github.a622572.trener;

import android.content.Context;

import java.util.Locale;

/** Язык интерфейса и голоса: L.t("по-русски", "in English"). Настройка общая — строка «язык / language» вверху экрана. */
final class L {
    static volatile boolean en = !"ru".equals(Locale.getDefault().getLanguage());

    static String t(String ru, String eng) { return en ? eng : ru; }

    /** Перечитать настройку (auto / ru / en). */
    static void update(Context c) { en = CoachService.voiceEn(c); }

    private L() {}
}
