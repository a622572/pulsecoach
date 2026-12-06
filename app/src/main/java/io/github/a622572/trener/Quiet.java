package io.github.a622572.trener;

import android.app.NotificationManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.ContactsContract;
import android.telecom.TelecomManager;
import android.telephony.PhoneStateListener;
import android.telephony.TelephonyManager;
import android.util.Log;

import java.util.HashMap;
import java.util.Map;

/**
 * Тишина на тренировке:
 * ПУСК -> «Не беспокоить»: мессенджеры и боты не звенят и не всплывают;
 * звонки проходят только из телефонной книги; приложение принимает их сам (в гарнитуру), тренировка идёт дальше, голос тренера молчит,
 * трубку кладут кнопкой гарнитуры. СТОП -> всё как было.
 */
public class Quiet {
    static final String TAG = "TrenerQuiet";
    final Context ctx; final NotificationManager nm; final TelephonyManager tm; final TelecomManager tc;
    final Handler h = new Handler(Looper.getMainLooper());
    final SharedPreferences sp;
    final Map<String, Long> unknownRang = new HashMap<>();
    boolean on = false, measureMode = false;
    Listener listener;

    interface Listener { void onCallStarted(); void onCallEnded(); }

    Quiet(Context c, Listener l) {
        ctx = c; listener = l;
        nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        tm = (TelephonyManager) c.getSystemService(Context.TELEPHONY_SERVICE);
        tc = (TelecomManager) c.getSystemService(Context.TELECOM_SERVICE);
        sp = c.getSharedPreferences("quiet", Context.MODE_PRIVATE);
        restoreIfLeft();
    }

    /** Если в прошлый раз «Тренер» упал посреди тренировки — вернуть телефон как было. */
    void restoreIfLeft() { if (sp.getBoolean("set", false)) restore(); }

    void start() { start(false); }

    /** measure = утренний замер: звонки и сообщения проходят только от избранных («звёздочка») контактов, сам не отвечаю. */
    void start(boolean measure) {
        if (on) return;
        on = true; measureMode = measure;
        try {
            if (nm.isNotificationPolicyAccessGranted()) {
                NotificationManager.Policy old = nm.getNotificationPolicy();
                sp.edit().putBoolean("set", true).putInt("filter", nm.getCurrentInterruptionFilter())
                        .putInt("cat", old.priorityCategories).putInt("calls", old.priorityCallSenders)
                        .putInt("msgs", old.priorityMessageSenders).putInt("vis", old.suppressedVisualEffects).apply();
                int vis = NotificationManager.Policy.SUPPRESSED_EFFECT_PEEK | NotificationManager.Policy.SUPPRESSED_EFFECT_STATUS_BAR
                        | NotificationManager.Policy.SUPPRESSED_EFFECT_BADGE | NotificationManager.Policy.SUPPRESSED_EFFECT_AMBIENT
                        | NotificationManager.Policy.SUPPRESSED_EFFECT_NOTIFICATION_LIST | NotificationManager.Policy.SUPPRESSED_EFFECT_LIGHTS
                        | NotificationManager.Policy.SUPPRESSED_EFFECT_FULL_SCREEN_INTENT;
                // без MEDIA «Не беспокоить» глушил бы голос тренера (и музыку) — звук мультимедиа и будильники пропускаем
                int sound = android.os.Build.VERSION.SDK_INT >= 28
                        ? NotificationManager.Policy.PRIORITY_CATEGORY_MEDIA | NotificationManager.Policy.PRIORITY_CATEGORY_ALARMS : 0;
                if (measure) nm.setNotificationPolicy(new NotificationManager.Policy(
                        NotificationManager.Policy.PRIORITY_CATEGORY_CALLS | NotificationManager.Policy.PRIORITY_CATEGORY_MESSAGES | sound,
                        NotificationManager.Policy.PRIORITY_SENDERS_STARRED, NotificationManager.Policy.PRIORITY_SENDERS_STARRED, 0));
                else nm.setNotificationPolicy(new NotificationManager.Policy(
                        NotificationManager.Policy.PRIORITY_CATEGORY_CALLS | sound,
                        NotificationManager.Policy.PRIORITY_SENDERS_CONTACTS, NotificationManager.Policy.PRIORITY_SENDERS_CONTACTS, vis));
                nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY);
                Log.i(TAG, "DND on");
            } else Log.w(TAG, "no DND access");
        } catch (Exception e) { Log.w(TAG, "DND on failed " + e); }
        if (!measure) try { tm.listen(psl, PhoneStateListener.LISTEN_CALL_STATE); } catch (Exception e) { Log.w(TAG, "listen failed " + e); }
    }

    void stop() {
        if (!on) return;
        on = false; measureMode = false;
        try { tm.listen(psl, PhoneStateListener.LISTEN_NONE); } catch (Exception ignored) {}
        restore();
    }

    void restore() {
        try {
            if (sp.getBoolean("set", false) && nm.isNotificationPolicyAccessGranted()) {
                nm.setNotificationPolicy(new NotificationManager.Policy(sp.getInt("cat", 0), sp.getInt("calls", 0), sp.getInt("msgs", 0), sp.getInt("vis", 0)));
                nm.setInterruptionFilter(sp.getInt("filter", NotificationManager.INTERRUPTION_FILTER_ALL));
                Log.i(TAG, "DND restored");
            }
        } catch (Exception e) { Log.w(TAG, "restore failed " + e); }
        sp.edit().putBoolean("set", false).apply();
    }

    boolean inContacts(String number) {
        if (number == null || number.isEmpty()) return false;
        try (Cursor c = ctx.getContentResolver().query(Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number)),
                new String[]{ContactsContract.PhoneLookup._ID}, null, null, null)) {
            return c != null && c.moveToFirst();
        } catch (Exception e) { return false; }
    }

    /** Проходит ли звонок: только из телефонной книги (незнакомые молчат всегда, даже повторно). */
    boolean allowed(String number) { return inContacts(number); }

    boolean inCall = false;
    final PhoneStateListener psl = new PhoneStateListener() {
        @Override public void onCallStateChanged(int state, String number) {
            Log.i(TAG, "call state " + state);
            if (state == TelephonyManager.CALL_STATE_RINGING) {
                if (on && allowed(number)) h.postDelayed(() -> {   // принять сам через секунду
                    try { if (tm.getCallState() == TelephonyManager.CALL_STATE_RINGING) { tc.acceptRingingCall(); Log.i(TAG, "answered"); } }
                    catch (Exception e) { Log.w(TAG, "answer failed " + e); }
                }, 1200);
            } else if (state == TelephonyManager.CALL_STATE_OFFHOOK) {
                if (!inCall) { inCall = true; if (listener != null) listener.onCallStarted(); }
            } else if (state == TelephonyManager.CALL_STATE_IDLE) {
                if (inCall) { inCall = false; if (listener != null) listener.onCallEnded(); }
            }
        }
    };
}
