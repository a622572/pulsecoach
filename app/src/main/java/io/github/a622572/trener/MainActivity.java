package io.github.a622572.trener;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Главный экран: состояние, этап и зона, пульс, время до конца этапа, скорость; кнопки ПУСК-ПАУЗА / СТОП. */
public class MainActivity extends Activity {
    static final int BLUE = Color.rgb(70, 150, 255);
    static final int RED = Color.rgb(230, 40, 40), ORANGE = Color.rgb(255, 165, 0), GREEN = Color.rgb(0, 220, 0), GRAY = Color.rgb(150, 150, 150);
    static final int GOLD = Color.rgb(255, 215, 0);
    TextView stateView, phaseView, zoneView, hrView, hrLabel, timeView, timeLabel, speedView, nextView, totalView;
    LinearLayout resBox; TextView resTitle, resStars, resPraise;
    final TextView[] resKey = new TextView[4], resVal = new TextView[4], resZt = new TextView[4];
    final LinearLayout[] resRow = new LinearLayout[4]; final View[] resBar = new View[4];
    Button goBtn, stopBtn;
    final Handler h = new Handler(Looper.getMainLooper());

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        L.update(this);
        // экран не гаснет и показывается поверх блокировки, пока «Тренер» открыт
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true); }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);
        root.setPadding(32, 20, 32, 24);
        root.setKeepScreenOn(true);

        // верх (тексты) занимает всё, что осталось над кнопками; кнопки всегда видны внизу
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.VERTICAL);
        top.setGravity(Gravity.CENTER_HORIZONTAL);
        root.addView(top, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // язык голоса: нажатие переключает авто → русский → English и даёт пробную фразу
        voiceBtn = text(14, GRAY, false);
        voiceBtn.setGravity(Gravity.END); voiceBtn.setPadding(0, 0, 0, 8);
        voiceBtn.setOnClickListener(v -> {
            String s = CoachService.voiceSetting(this);
            String n = "auto".equals(s) ? "ru" : "ru".equals(s) ? "en" : "auto";
            getSharedPreferences(CoachService.VOICE_PREFS, MODE_PRIVATE).edit().putString(CoachService.VOICE_LANG, n).apply();
            L.update(this); send("voice"); recreate();
        });
        showVoice();
        root.addView(voiceBtn, 0, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        stateView = text(14, GRAY, false);
        phaseView = text(34, Color.WHITE, true);
        zoneView = text(20, Color.WHITE, true);
        hrView = text(90, GREEN, true);
        hrLabel = text(16, GRAY, false); hrLabel.setText(L.t("пульс", "heart rate"));
        timeView = text(64, Color.WHITE, true);
        timeLabel = text(16, GRAY, false);
        speedView = text(22, Color.WHITE, true);
        for (TextView t : new TextView[]{stateView, phaseView, zoneView, speedView}) { t.setSingleLine(true); t.setEllipsize(android.text.TextUtils.TruncateAt.END); }
        for (View v : new View[]{stateView, phaseView, zoneView, hrView, hrLabel, timeView, timeLabel, speedView}) top.addView(v);

        // рамка «дальше» и «до конца тренировки» на беге
        nextView = text(22, Color.WHITE, false);
        android.graphics.drawable.GradientDrawable fr = new android.graphics.drawable.GradientDrawable();
        fr.setStroke(4, Color.rgb(68, 68, 68)); fr.setCornerRadius(20); nextView.setBackground(fr);
        nextView.setPadding(10, 8, 10, 8);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nlp.setMargins(0, 16, 0, 0); nextView.setLayoutParams(nlp);
        totalView = text(22, Color.rgb(204, 204, 204), false);
        top.addView(nextView); top.addView(totalView);
        nextView.setVisibility(View.GONE); totalView.setVisibility(View.GONE);

        // экран результатов после бега
        resBox = new LinearLayout(this); resBox.setOrientation(LinearLayout.VERTICAL); resBox.setGravity(Gravity.CENTER_HORIZONTAL);
        resTitle = text(30, GREEN, true); resTitle.setText(L.t("Бег закончен", "Run complete"));
        resStars = text(54, GOLD, false);
        resPraise = text(22, GOLD, false);
        resBox.addView(resTitle); resBox.addView(resStars); resBox.addView(resPraise);
        for (int i = 0; i < 4; i++) {
            LinearLayout r = new LinearLayout(this); r.setOrientation(LinearLayout.HORIZONTAL); r.setPadding(8, 6, 8, 0);
            resKey[i] = text(22, Color.WHITE, false); resKey[i].setGravity(Gravity.START);
            resVal[i] = text(22, Color.WHITE, true); resVal[i].setGravity(Gravity.END);
            r.addView(resKey[i], new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            r.addView(resVal[i], new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            resRow[i] = r; resBox.addView(r);
        }
        for (int z = 1; z <= 3; z++) {
            LinearLayout r = new LinearLayout(this); r.setOrientation(LinearLayout.HORIZONTAL); r.setGravity(Gravity.CENTER_VERTICAL); r.setPadding(8, 10, 8, 0);
            TextView k = text(19, Color.WHITE, false); k.setText(L.t("Зона ", "Zone ") + z + "  ");
            resBar[z] = new View(this); resBar[z].setBackgroundColor(zoneColor(z));
            resZt[z] = text(19, Color.WHITE, false);
            r.addView(k); r.addView(resBar[z], new LinearLayout.LayoutParams(10, 34)); r.addView(resZt[z]);
            resBox.addView(r);
        }
        resBox.setVisibility(View.GONE);
        top.addView(resBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));


        goBtn = button(L.t("ПУСК", "START"), Color.rgb(200, 20, 20), this::goPause, 0);
        stopBtn = button(L.t("СТОП", "STOP"), Color.rgb(90, 90, 90), this::stopPressed, 20);
        goBtn.setOnLongClickListener(v -> { backStep(); return true; });   // долгое нажатие на СДЕЛАНО — шаг назад
        root.addView(goBtn); root.addView(stopBtn);
        setContentView(root);

        requestNeededPermissions();
        send("connect");   // служба нужна всегда (датчики — только для замера и бега, см. CoachService.wakeUp)
    }

    /** Разрешения для поиска датчика (Bluetooth, геолокация), звонков и контактов («Не беспокоить»). */
    void requestNeededPermissions() {
        if (Build.VERSION.SDK_INT < 23) return;
        java.util.List<String> need = new java.util.ArrayList<>();
        java.util.List<String> all = new java.util.ArrayList<>(java.util.Arrays.asList(
                android.Manifest.permission.ACCESS_FINE_LOCATION,   // поиск BLE-датчиков на Android 6–12 (и в режиме совместимости выше)
                android.Manifest.permission.READ_CONTACTS, android.Manifest.permission.READ_PHONE_STATE,
                android.Manifest.permission.READ_CALL_LOG));
        if (Build.VERSION.SDK_INT >= 26) all.add(android.Manifest.permission.ANSWER_PHONE_CALLS);
        if (Build.VERSION.SDK_INT >= 31) { all.add("android.permission.BLUETOOTH_SCAN"); all.add("android.permission.BLUETOOTH_CONNECT"); }
        if (Build.VERSION.SDK_INT >= 33) all.add("android.permission.POST_NOTIFICATIONS");
        for (String p : all) if (checkSelfPermission(p) != android.content.pm.PackageManager.PERMISSION_GRANTED) need.add(p);
        if (!need.isEmpty()) requestPermissions(need.toArray(new String[0]), 1);
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        send("sensors");   // права выданы — запускаем поиск датчика заново
    }

    TextView voiceBtn;
    void showVoice() {
        String s = CoachService.voiceSetting(this);
        voiceBtn.setText("язык / language: " + ("ru".equals(s) ? "русский" : "en".equals(s) ? "English"
                : "авто / auto (" + (CoachService.voiceEn(this) ? "English" : "русский") + ")"));
    }

    TextView text(int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setTextSize(sp); t.setTextColor(color); t.setGravity(Gravity.CENTER);
        if (bold) t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        return t;
    }

    Button button(String label, int color, Runnable r, int topMargin) {
        Button btn = new Button(this);
        btn.setText(label); btn.setTextSize(24); btn.setTextColor(Color.WHITE); btn.setBackgroundColor(color);
        btn.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 170);
        lp.setMargins(0, topMargin, 0, 0);
        btn.setLayoutParams(lp);
        btn.setOnClickListener(v -> r.run());
        return btn;
    }

    void send(String mode) {
        Intent i = new Intent(this, CoachService.class).putExtra("mode", mode);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i); else startService(i);
    }

    void goPause() {
        if (CoachService.resultsOn) return;   // на экране результатов ПАУЗА серая, не работает
        int ask = Plan.asking(this);
        if (ask >= 0) {   // «уже сделано — повторить?»: средняя кнопка = делаем заново
            Plan.answer(this, ask, true);
            if (ask == 0) send("measure"); else if (ask == 1) send("go");
            return;
        }
        int st = Plan.stage(this);
        if (st == 3) { Plan.startRepeat(this); return; }                 // ПОВТОРИТЬ
        if (st == 0) { if (!CoachService.measOn && CoachService.measPrep < 0) send("measure"); return; }   // синий ЗАМЕР
        int si = Strength.index(this);
        if (si >= 0) { Strength.done(this); return; }          // силовые: зелёная СДЕЛАНО
        if (st == 3) return;
        if (CoachService.programOn && !CoachService.paused) send("pause"); else send("go");
    }

    void stopPressed() {
        if (CoachService.resultsOn) { CoachService.resultsOn = false; return; }   // ДАЛЬШЕ -> силовые
        int ask = Plan.asking(this);
        if (ask >= 0) { Plan.answer(this, ask, false); return; }           // ДАЛЬШЕ
        int st = Plan.stage(this);
        if (st == 0) { if (measuring()) send("skipmeasure"); else exitApp(); return; }   // СТОП замера / ВЫЙТИ
        if (st == 3) { exitApp(); return; }
        int si = Strength.index(this);
        if (si >= 0) { Strength.finish(this); return; }                    // в силовых СТОП = на сегодня всё
        if (CoachService.programOn || CoachService.prepLeft >= 0) send("stop");   // бег засчитан, служба сама переходит к силовым
        else exitApp();                                                    // ничего не начато — ВЫЙТИ, план не трогаю
    }

    static boolean measuring() { return CoachService.measOn || CoachService.measPrep >= 0; }

    /** ВЫЙТИ: закрыть «Тренер», ход плана не меняется. */
    void exitApp() {
        CoachService.measResult = "";
        send("exit");
        h.removeCallbacks(ui);
        finishAndRemoveTask();
    }

    void backStep() {
        if (CoachService.resultsOn || Plan.asking(this) >= 0) return;
        if (Strength.back(this)) {
            android.os.Vibrator vb = (android.os.Vibrator) getSystemService(VIBRATOR_SERVICE);
            try {
                if (Build.VERSION.SDK_INT >= 26) vb.vibrate(android.os.VibrationEffect.createOneShot(250, android.os.VibrationEffect.DEFAULT_AMPLITUDE));
                else vb.vibrate(250);
            } catch (Exception ignored) {}
        }
    }

    int askShown = -1;
    /** «Уже сделано — повторить?» после ПОВТОРИТЬ. */
    void askUi(int s) {
        showRunViews(false); stopBtn.setVisibility(View.VISIBLE);
        if (s <= 1 && askShown != s) send("sensors");   // датчики заранее, пока читает вопрос
        askShown = s;
        int c = s == 0 ? BLUE : s == 1 ? RED : GREEN;
        phaseView.setText(s == 0 ? L.t("Замер уже сделан", "Measurement already done") : s == 1 ? L.t("Бег уже сделан", "Run already done") : L.t("Силовые уже сделаны", "Strength already done")); phaseView.setTextColor(c);
        zoneView.setText(s == 0 ? L.t("Повторить?", "Repeat?") : L.t("Начать заново?", "Start over?")); zoneView.setTextColor(Color.WHITE);
        timeView.setText(s == 2 ? L.t("с первого упражнения", "from the first exercise") : ""); timeView.setTextColor(GRAY); timeView.setTextSize(24);
        speedView.setText(L.t("старые записи сохранятся", "old records are kept")); speedView.setTextColor(GRAY); speedView.setTextSize(22);
        goBtn.setText(s == 0 ? L.t("ЗАМЕР", "MEASURE") : s == 1 ? L.t("ПУСК", "START") : L.t("ЗАНОВО", "RESTART"));
        goBtn.setBackgroundColor(s == 0 ? Color.rgb(30, 110, 220) : s == 1 ? Color.rgb(200, 20, 20) : Color.rgb(0, 150, 60));
        stopBtn.setText(L.t("ДАЛЬШЕ", "NEXT"));
    }

    static int zoneColor(int z) { return z == 3 ? RED : z == 2 ? ORANGE : z == 1 ? GREEN : Color.WHITE; }

    final Runnable ui = new Runnable() {
        @Override public void run() {
            int ask = Plan.asking(MainActivity.this);
            if (ask >= 0) { askUi(ask); h.postDelayed(this, 300); return; }
            askShown = -1;
            if (CoachService.resultsOn) { resultsUi(); h.postDelayed(this, 300); return; }
            resMode(false);
            int st = Plan.stage(MainActivity.this);
            if (st == 0) { morningUi(); h.postDelayed(this, 300); return; }
            int si = Strength.index(MainActivity.this);
            if (si >= 0) { strengthUi(si); h.postDelayed(this, 300); return; }
            if (st == 3) { strengthUi(Strength.list(MainActivity.this).length); h.postDelayed(this, 300); return; }
            showRunViews(true); stopBtn.setVisibility(View.VISIBLE);
            stopBtn.setText(CoachService.programOn || CoachService.prepLeft >= 0 ? L.t("СТОП", "STOP") : L.t("ВЫЙТИ", "EXIT"));
            long now = System.currentTimeMillis();
            boolean hrFresh = now - CoachService.lastHrAt < 8000;
            int hr = CoachService.hr;
            String foot = FootPod.live ? L.t("кроссовок: есть", "foot pod: OK") : FootPod.state.startsWith(L.t("кроссовок: ищу", "foot pod: searching")) ? L.t("кроссовок: ищу (потопай)", "foot pod: searching (stomp)") : FootPod.state;
            stateView.setText(CoachService.sensorState + "  ·  " + foot);

            int tz = CoachService.targetZone;
            phaseView.setText(CoachService.phaseName); phaseView.setTextColor(zoneColor(tz));
            boolean idle = !CoachService.programOn && CoachService.prepLeft < 0;
            if (idle && CoachService.alive) phaseView.setText(CoachService.programName());
            zoneView.setText(CoachService.paused ? L.t("на паузе", "paused") : idle ? L.t("сегодня · нажми ПУСК", "today · press START") : CoachService.zoneText);
            zoneView.setTextColor(CoachService.paused ? Color.rgb(120, 190, 255) : zoneColor(tz));
            boolean showMeas = idle && !CoachService.measResult.isEmpty();   // сразу после замера: итог, дальше ПУСК или ВЫЙТИ
            if (showMeas) {
                phaseView.setText(L.t("Замер готов", "Measurement done")); phaseView.setTextColor(BLUE);
                zoneView.setText(CoachService.measResult); zoneView.setTextColor(BLUE);
            }

            hrView.setText(hrFresh && hr > 0 ? String.valueOf(hr) : "--");
            hrView.setTextColor(hr >= CoachService.Z3 ? RED : hr >= CoachService.Z2 ? ORANGE : hr >= CoachService.Z1 ? GREEN : Color.CYAN);   // пороги зон — из plan.json (hr_max / zones)

            boolean test = CoachService.programIdx == 0 || CoachService.programIdx == 3;
            if (CoachService.prepLeft >= 0) {
                timeView.setText(String.valueOf(Math.max(CoachService.prepLeft, 0))); timeView.setTextColor(Color.WHITE); timeLabel.setText(L.t("подготовка", "get ready"));
            } else if (CoachService.programOn) {
                int l = CoachService.phaseLeft;
                timeView.setText(String.format(Locale.US, "%d:%02d", l / 60, l % 60)); timeView.setTextColor(tz > 0 ? zoneColor(tz) : Color.WHITE);
                timeLabel.setText(test ? L.t("до конца ступени", "step time left") : L.t("до конца этапа", "segment time left"));
            } else { timeView.setText(""); timeLabel.setText(showMeas ? L.t("дальше: ", "next: ") + CoachService.programName() + L.t(" — ПУСК", " — START") : ""); }

            // скорость, которую ставить на дорожке (на тесте она уже в строке зоны)
            boolean going = CoachService.programOn || CoachService.prepLeft >= 0;
            float ts = CoachService.targetSpeed;
            if (CoachService.programOn && ts > 0 && !test) {
                speedView.setText(String.format(new Locale("ru"), L.t("скорость %.1f км/ч", "speed %.1f km/h"), ts));
                speedView.setTextColor(Color.WHITE); speedView.setTextSize(34);
            } else { speedView.setText(""); speedView.setTextSize(22); }
            nextView.setVisibility(going ? View.VISIBLE : View.GONE); totalView.setVisibility(going ? View.VISIBLE : View.GONE);
            if (going) {
                String n2 = CoachService.next2;
                String col = CoachService.nextZone > 0 ? String.format("#%06X", zoneColor(CoachService.nextZone) & 0xFFFFFF) : "#CCCCCC";
                nextView.setText(android.text.Html.fromHtml(CoachService.next1 + (n2.isEmpty() ? "" : "<br><font color='" + col + "'>" + n2 + "</font>")));
                totalView.setText(android.text.Html.fromHtml(L.t("до конца тренировки <b>", "workout time left <b>") + CoachService.mmss(CoachService.totalLeft) + "</b>"));
            }

            boolean running = CoachService.programOn && !CoachService.paused;
            goBtn.setText(running ? L.t("ПАУЗА", "PAUSE") : L.t("ПУСК", "START"));
            goBtn.setBackgroundColor(running ? Color.rgb(30, 150, 230) : Color.rgb(200, 20, 20));
            h.postDelayed(this, 300);
        }
    };

    /** Утренний замер: синий ЗАМЕР, «Калибровка n/7», 3 минуты лёжа. */
    void morningUi() {
        showRunViews(true); stopBtn.setVisibility(View.VISIBLE);
        long now = System.currentTimeMillis();
        boolean hrFresh = now - CoachService.lastHrAt < 8000; int hr = CoachService.hr;
        stateView.setText(CoachService.sensorState);
        phaseView.setText(L.t("Утренний замер", "Morning check")); phaseView.setTextColor(BLUE);
        int n = Plan.morningCount(this) + 1;
        zoneView.setText(n <= 7 ? L.t("Калибровка ", "Calibration ") + n + "/7" : L.t("сравню с нормой", "comparing with your norm")); zoneView.setTextColor(BLUE);
        hrView.setText(hrFresh && hr > 0 ? String.valueOf(hr) : "--"); hrView.setTextColor(BLUE);
        if (CoachService.measPrep >= 0) { timeView.setText(String.valueOf(Math.max(CoachService.measPrep, 0))); timeLabel.setText(L.t("ложись", "lie down")); }
        else if (CoachService.measOn) { int l = CoachService.measLeft; timeView.setText(String.format(Locale.US, "%d:%02d", l / 60, l % 60)); timeLabel.setText(L.t("лежи спокойно", "lie still")); }
        else { timeView.setText(""); timeLabel.setText(hrFresh ? L.t("датчик на месте — жми ЗАМЕР", "sensor is on — press MEASURE") : L.t("надень датчик", "put on the sensor")); }
        timeView.setTextColor(BLUE);
        speedView.setText("");
        goBtn.setText(L.t("ЗАМЕР", "MEASURE")); goBtn.setBackgroundColor(Color.rgb(30, 110, 220));
        stopBtn.setText(measuring() ? L.t("СТОП", "STOP") : L.t("ВЫЙТИ", "EXIT"));
    }

    /** Переключение на экран результатов и обратно. */
    void resMode(boolean on) {
        int v = on ? View.GONE : View.VISIBLE;
        for (View x : new View[]{phaseView, zoneView, timeView, speedView}) x.setVisibility(v);
        if (on) { for (View x : new View[]{stateView, hrView, hrLabel, timeLabel, nextView, totalView}) x.setVisibility(View.GONE); }
        else {
            if (!(CoachService.programOn || CoachService.prepLeft >= 0)) { nextView.setVisibility(View.GONE); totalView.setVisibility(View.GONE); }
            goBtn.setTextColor(Color.WHITE); stopBtn.setBackgroundColor(Color.rgb(90, 90, 90));
        }
        resBox.setVisibility(on ? View.VISIBLE : View.GONE);
    }

    final String[] PRAISE =   // не static: пересоздаётся при смене языка
        {"", L.t("За участие", "For showing up"), L.t("Нормально", "Not bad"), L.t("Красава, выдержал!", "Awesome, you made it!")};
    void resultsUi() {
        resMode(true);
        int s = Math.max(1, Math.min(3, CoachService.resStars));
        resStars.setText("★★★".substring(0, s)); resPraise.setText(PRAISE[s]);
        resKey[0].setText(L.t("Время", "Time")); resVal[0].setText(CoachService.mmss(CoachService.resSec));
        resKey[1].setText(L.t("Дистанция", "Distance"));
        resVal[1].setText(CoachService.resKm >= 0 ? String.format(new Locale("ru"), L.t("≈ %.1f км", "≈ %.1f km"), CoachService.resKm) : "—");
        resKey[2].setText(L.t("Пульс ср. / макс", "HR avg / max"));
        resVal[2].setText(CoachService.resAvg > 0 ? CoachService.resAvg + " / " + CoachService.resMax : "—");
        boolean lab = !CoachService.resLabel.isEmpty();
        resRow[3].setVisibility(lab ? View.VISIBLE : View.GONE);
        if (lab) { resKey[3].setText(CoachService.resLabel); resVal[3].setText(CoachService.resDone + L.t(" из ", " of ") + CoachService.resOf); }
        int[] zs = CoachService.resZone; int mx = Math.max(1, Math.max(zs[1], Math.max(zs[2], zs[3])));
        for (int z = 1; z <= 3; z++) {
            ViewGroup.LayoutParams lp = resBar[z].getLayoutParams(); lp.width = Math.max(6, 380 * zs[z] / mx); resBar[z].setLayoutParams(lp);
            resZt[z].setText("  " + CoachService.mmss(zs[z]));
        }
        goBtn.setText(L.t("ПАУЗА", "PAUSE")); goBtn.setBackgroundColor(Color.rgb(90, 90, 90)); goBtn.setTextColor(Color.rgb(187, 187, 187));
        stopBtn.setVisibility(View.VISIBLE);
        stopBtn.setText(Strength.list(this).length > 0 ? L.t("ДАЛЬШЕ → СИЛОВЫЕ", "NEXT → STRENGTH") : L.t("ДАЛЬШЕ", "NEXT"));
        stopBtn.setBackgroundColor(Color.rgb(30, 150, 230));
    }

    void showRunViews(boolean on) {
        int v = on ? View.VISIBLE : View.GONE;
        stateView.setVisibility(v); hrView.setVisibility(v); hrLabel.setVisibility(v); timeLabel.setVisibility(v);
        timeView.setTextSize(on ? 64 : 30);
    }

    /** Силовые: упражнение и схема крупно, зелёная СДЕЛАНО. */
    void strengthUi(int si) {
        showRunViews(false); speedView.setTextSize(22);
        int n = Strength.list(this).length;
        if (si >= n) {
            phaseView.setText(L.t("День закончен", "Day complete")); phaseView.setTextColor(GREEN);
            zoneView.setText(L.t("молодец!", "well done!")); zoneView.setTextColor(GREEN);
            timeView.setText(""); speedView.setText("");
            goBtn.setText(L.t("ПОВТОРИТЬ", "REPEAT")); goBtn.setBackgroundColor(Color.rgb(200, 120, 0));
            stopBtn.setVisibility(View.VISIBLE); stopBtn.setText(L.t("ВЫЙТИ", "EXIT"));
        } else {
            phaseView.setText(Strength.list(this)[si][0]); phaseView.setTextColor(GREEN);
            zoneView.setText(L.t("упражнение ", "exercise ") + (si + 1) + L.t(" из ", " of ") + n); zoneView.setTextColor(GRAY);
            String scheme = Strength.list(this)[si][1];
            int lines = scheme.split("\n").length;   // круг — много строк, шрифт меньше, чтобы влезло
            timeView.setText(scheme); timeView.setTextColor(Color.WHITE); timeView.setTextSize(lines > 2 ? 24 : 30);
            speedView.setText(si + 1 < n ? L.t("дальше: ", "next: ") + Strength.list(this)[si + 1][0] : L.t("это последнее", "this is the last one")); speedView.setTextColor(GRAY);
            goBtn.setText(L.t("СДЕЛАНО", "DONE")); goBtn.setBackgroundColor(Color.rgb(0, 150, 60));
            stopBtn.setVisibility(View.VISIBLE); stopBtn.setText(L.t("СТОП", "STOP"));
        }
    }

    @Override protected void onResume() { super.onResume(); h.post(ui); }
    @Override protected void onPause() { super.onPause(); h.removeCallbacks(ui); }
}
