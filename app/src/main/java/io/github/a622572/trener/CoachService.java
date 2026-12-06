package io.github.a622572.trener;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.ParcelUuid;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Тренер:
 * датчики подключаются сразу при открытии; ПУСК = проверка вслух, 10 с подготовки, «три, два, один, поехали»;
 * ПАУЗА замораживает всё и молчит; в работе каждые 30 с «сколько осталось», в конце 20, 10 и «три, два, один, отдых»;
 * в отдыхе и разминке только «двадцать секунд до работы» и отсчёт; разминка и заминка молча, кроме выхода из зоны.
 */
public class CoachService extends Service {
    static final String PREFS = "sensor", PREF_HR_ADDR = "hr_addr";   // запомненный адрес нагрудного датчика
    static final UUID HR_SERVICE = UUID.fromString("0000180d-0000-1000-8000-00805f9b34fb");
    static final UUID HR_CHAR = UUID.fromString("00002a37-0000-1000-8000-00805f9b34fb");
    static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    // границы зон пульса; считаются из plan.json ("hr_max" или "zones"), по умолчанию 60/70/80/90 % от 190
    static volatile int Z1 = 114, Z2 = 133, Z3 = 152, ZMAX = 171;
    static void loadZones(Context c) { int[] z = Plan.zones(c); Z1 = z[0]; Z2 = z[1]; Z3 = z[2]; ZMAX = z[3]; }
    static String zText1() { return L.t("Зона 1   до ", "Zone 1   below ") + Z2; }
    static String zText2() { return L.t("Зона 2   ", "Zone 2   ") + Z2 + "–" + (Z3 - 1); }
    static String zText3() { return L.t("Зона 3   ", "Zone 3   ") + Z3 + "–" + ZMAX; }
    static final int WORK_N = 5, WORK_SEC = 180, REST_SEC = 120, WARM_SEC = 8 * 60, COOL_SEC = 5 * 60, PREP_SEC = 12;
    static final String[] PROGRAMS = {"Тест скоростей", "Спокойный 45", "Интервалы " + WORK_N + "×3", "Калибровка"};
    // выбора на экране нет — программу на день задаёт plan.json (0 тест, 1 спокойный, 2 интервалы, 3 калибровка)
    static volatile int programIdx = 0;
    static volatile int ivN = WORK_N;   // число повторов из plan.json ("work_n")
    static final String[] PROGRAMS_EN = {"Speed test", "Easy 45", "", "Calibration"};
    static String programName() { return programIdx == 2 ? L.t("Интервалы ", "Intervals ") + ivN + "×3" : L.t(PROGRAMS[programIdx], PROGRAMS_EN[programIdx]); }

    enum Kind { WARM, WORK, REST, COOL, STEADY, SPEED }
    static class Phase {
        final Kind kind; final String name, zoneText; final int dur, lo, hi, zone; float speed = 0;
        String nx = "";   // фраза «Далее …» для объявления этого этапа за 20 с
        Phase(Kind k, String n, int d, int lo, int hi, int z, String zt) { kind = k; name = n; dur = d; this.lo = lo; this.hi = hi; zone = z; zoneText = zt; }
        Phase nx(String k) { nx = k; return this; }
        Phase v(float s) { speed = s; return this; }
    }
    /** Ступенька теста: скорость дорожки задаёт «Тренер». */
    static Phase step(String n, float v, int sec) {
        Phase p = new Phase(Kind.SPEED, n, sec, 0, 999, 0, L.t("скорость ", "speed ") + sp(v) + L.t(" км/ч", " km/h"));
        p.speed = v; return p;
    }
    /** 8 -> «8», 8.5 -> «8,5» */
    static String sp(float v) { int t = Math.round(v * 10); return t % 10 == 0 ? String.valueOf(t / 10) : (t / 10) + "," + (t % 10); }
    static String mmss(int s) { return String.format(Locale.US, "%d:%02d", s / 60, s % 60); }

    // ---------- экран бега: что дальше и сколько до конца тренировки ----------
    static volatile String next1 = "", next2 = ""; static volatile int nextZone = 0, totalLeft = 0;
    void calcNext() {
        int from = programOn ? phaseIdx + 1 : 0;
        int left = programOn ? phaseLeft : 0;
        for (int i = from; i < plan.size(); i++) left += plan.get(i).dur;
        totalLeft = left;
        Phase nx = from < plan.size() ? plan.get(from) : null;
        if (nx == null) { next1 = L.t("дальше: <b>конец тренировки</b>", "next: <b>end of workout</b>"); next2 = ""; nextZone = 0; return; }
        if (nx.kind == Kind.SPEED) {
            next1 = L.t("дальше: <b>", "next: <b>") + sp(nx.speed) + L.t(" км/ч · ", " km/h · ") + mmss(nx.dur) + "</b>";
            StringBuilder b = new StringBuilder();
            for (int i = from + 1, k = 0; i < plan.size() && k < 4; i++, k++) b.append(k == 0 ? L.t("потом ", "then ") : " · ").append(sp(plan.get(i).speed));
            next2 = b.toString(); nextZone = 0;
        } else {
            String nm = nx.kind == Kind.WORK ? L.t("Работа", "Work") : nx.name;
            next1 = L.t("дальше: <b>", "next: <b>") + nm + " " + mmss(nx.dur) + "</b>";
            next2 = nx.zoneText.replaceAll("\\s{2,}", " · ").replace(L.t("Зона", "Zone"), L.t("зона", "zone")); nextZone = nx.zone;
        }
    }

    // ---------- экран результатов после бега ----------
    static volatile boolean resultsOn = false;
    static volatile int resSec, resAvg, resMax, resDone, resOf, resStars; static volatile float resKm = -1;
    static volatile String resLabel = ""; static volatile int[] resZone = new int[4];
    long hrSum = 0; int hrCnt = 0, hrMaxV = 0, workSec = 0, workZ3 = 0; double km = 0; boolean kmAny = false;

    void finishResults(boolean finished) {
        int planned = 0, works = 0, steps = 0, worksDone = 0, stepsDone = 0;
        for (int i = 0; i < plan.size(); i++) {
            Phase p = plan.get(i); planned += p.dur;
            boolean done = finished || i < phaseIdx;
            if (p.kind == Kind.WORK) { works++; if (done) worksDone++; }
            if (p.kind == Kind.SPEED && (p.nx.startsWith("nx_step") || "nx_last".equals(p.nx))) { steps++; if (done) stepsDone++; }
        }
        resSec = totalSec; resAvg = hrCnt > 0 ? (int) (hrSum / hrCnt) : 0; resMax = hrMaxV;
        resKm = kmAny ? (float) km : -1; resZone = zoneSec.clone();
        if (works > 0) { resLabel = L.t("Интервалы", "Intervals"); resDone = worksDone; resOf = works; }
        else if (steps > 0) { resLabel = L.t("Ступеньки", "Steps"); resDone = stepsDone; resOf = steps; }
        else { resLabel = ""; }
        // звёзды: весь план — 3 (на интервалах ещё и работа в зоне 3 хотя бы наполовину), больше 60% времени — 2, иначе 1 «за участие»
        if (finished) resStars = (works > 0 && workSec > 0 && workZ3 * 2 < workSec) ? 2 : 3;
        else resStars = planned > 0 && totalSec >= planned * 0.6 ? 2 : 1;
        resultsOn = totalSec > 0;
    }
    static String spKey(float v) { int t = Math.round(v * 10); return "sp_" + (t / 10) + "_" + (t % 10); }
    static volatile float targetSpeed = 0;

    // состояние для экрана
    static volatile boolean alive = false, programOn = false, paused = false;
    static volatile int hr = 0, prepLeft = -1, phaseLeft = 0, targetZone = 0, totalSec = 0;
    static volatile long lastHrAt = 0;
    static volatile String phaseName = "", zoneText = "", sensorState = L.t("пульс: ищу", "HR: searching"), lastSaid = "";
    static volatile int[] zoneSec = new int[4];
    static CoachService instance;

    final Handler h = new Handler(Looper.getMainLooper());
    final List<Phase> plan = new ArrayList<>();
    int phaseIdx = -1, phaseT = 0;
    long lastCueAt = 0, lastLostSay = 0, lastFootLostSay = 0, hrLostSince = 0;
    boolean wasOut = false, hrAnn = false, footAnn = false, footWasLive = false;
    BluetoothGatt gatt; int connectFails = 0;
    AudioManager am; FileWriter log; PowerManager.WakeLock wl; FootPod foot; Quiet quiet; boolean autoPaused = false;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        instance = this;
        L.update(this);
        String mode = intent != null ? intent.getStringExtra("mode") : null;
        if ("exit".equals(mode)) {   // ВЫЙТИ: закрыть без изменений в плане
            if (alive) stopAll(); else { stopForeground(true); stopSelf(); }
            return START_NOT_STICKY;
        }
        if (!alive) wakeUp();
        if ("sensors".equals(mode)) ensureSensors();
        if ("voice".equals(mode) && !programOn && !measOn && !speaking()) { q.clear(); say("inzone"); }   // язык сменили — пробная фраза
        if ("go".equals(mode)) go();
        else if ("pause".equals(mode)) pause();
        else if ("stop".equals(mode)) stopAll();
        else if ("measure".equals(mode)) startMeasure();
        else if ("skipmeasure".equals(mode)) skipMeasure();
        return START_STICKY;
    }

    /** Открыли приложение: служба на переднем плане, датчики подключаются сразу. */
    void wakeUp() {
        alive = true;
        startFg();
        am = (AudioManager) getSystemService(AUDIO_SERVICE);
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "trainer:run"); wl.acquire(4 * 3600 * 1000L);
        int pr0 = Plan.run(this); if (pr0 >= 0) programIdx = pr0;
        buildPlan();
        programOn = false; paused = false; prepLeft = -1; phaseIdx = -1; hr = 0; zoneSec = new int[4];
        phaseName = programName(); zoneText = L.t("нажми ПУСК", "press START"); targetZone = 0; phaseLeft = 0;
        hrAnn = false; footAnn = false; footWasLive = false;
        sensorsOn = false;
        if (Plan.stage(this) <= 1) ensureSensors();   // в силовых датчики не нужны
        quiet = new Quiet(this, new Quiet.Listener() {   // звонок принят — тренировка идёт, голос молчит
            @Override public void onCallStarted() {   // тренировка идёт дальше, голос молчит
                clearQ("call"); try { if (mp != null) { plog("current", "cut_call"); playId++; mp.stop(); mp.release(); mp = null; } } catch (Exception ignored) { mp = null; }
                if (ttsBusy) { playId++; ttsBusy = false; plog("current", "cut_call"); try { tts.stop(); } catch (Exception ignored) {} }
            }
            @Override public void onCallEnded() { }
        });
        h.removeCallbacks(tick); h.postDelayed(tick, 1000);
    }

    boolean sensorsOn = false;
    void ensureSensors() {
        if (sensorsOn) return;
        sensorsOn = true; connect(); foot = new FootPod(this); foot.start();
    }

    void buildPlan() {
        plan.clear();
        loadZones(this);
        if (programIdx == 0) {   // тест по скоростям: разминка шагом, лестница вверх 5–10,4, отдых 6,2, контроль вниз, заминка
            plan.add(step(L.t("Разминка шагом", "Walking warm-up"), 4.5f, 4 * 60).nx("nx_warm0"));
            int n = 0;
            for (int t = 50; t <= 100; t += 5) { n++; plan.add(step(L.t("Ступенька ", "Step ") + n, t / 10f, 90).nx("nx_step_" + n)); }
            plan.add(step(L.t("Ступенька ", "Step ") + (++n), 10.4f, 90).nx("nx_last"));
            plan.add(step(L.t("Отдых", "Rest"), 6.2f, 3 * 60).nx("nx_rest0"));
            plan.add(step(L.t("Контроль 1/3", "Control 1/3"), 9.5f, 90).nx("nx_control"));
            plan.add(step(L.t("Контроль 2/3", "Control 2/3"), 8.5f, 90).nx("nx_control"));
            plan.add(step(L.t("Контроль 3/3", "Control 3/3"), 7.5f, 90).nx("nx_control"));
            plan.add(step(L.t("Заминка", "Cool-down"), 4.5f, 5 * 60).nx("nx_cool0"));
            return;
        }
        if (programIdx == 3) {   // калибровка: разминка 4 мин на 5; 10 ступеней по 3 мин 6,0→10,5; отдых 3 мин 6,2; заминка 5 мин. Защиты по пульсу нет
            plan.add(step(L.t("Разминка", "Warm-up"), 5.0f, 4 * 60).nx("nx_warm0"));
            for (int i = 1; i <= 10; i++) plan.add(step(L.t("Ступень ", "Step ") + i + "/10", 5.5f + 0.5f * i, 3 * 60).nx(i == 10 ? "nx_last" : "nx_step_" + i));
            plan.add(step(L.t("Отдых", "Rest"), 6.2f, 3 * 60).nx("nx_rest0"));
            plan.add(step(L.t("Заминка", "Cool-down"), 5.0f, 5 * 60).nx("nx_cool0"));
            return;
        }
        // скорости из plan.json ("speeds"), иначе значения по умолчанию
        float vWarm = Plan.speed(this, "warm", 6.5f), vSteady = Plan.speed(this, "steady", 8.0f), vWork = Plan.speed(this, "work", 9.5f),
              vRest = Plan.speed(this, "rest", 6.2f), vCool = Plan.speed(this, "cool", 5.0f);
        if (programIdx == 1) {   // спокойный: разминка 5, зона 2 35 мин, заминка 5
            plan.add(new Phase(Kind.WARM, L.t("Разминка", "Warm-up"), 5 * 60, 0, Z2, 1, zText1()).v(vWarm).nx("nx_warm"));
            plan.add(new Phase(Kind.STEADY, L.t("Основная часть", "Main set"), 35 * 60, Z2, Z3 - 1, 2, zText2()).v(vSteady).nx("nx_steady"));
            plan.add(new Phase(Kind.COOL, L.t("Заминка", "Cool-down"), 5 * 60, 0, Z2, 1, zText1()).v(vCool).nx("nx_cool"));
            return;
        }
        int wn = Plan.workN(this, WORK_N);
        ivN = wn;
        plan.add(new Phase(Kind.WARM, L.t("Разминка", "Warm-up"), WARM_SEC, 0, Z2, 1, zText1()).v(vWarm).nx("nx_warm"));
        for (int i = 1; i <= wn; i++) {
            plan.add(new Phase(Kind.WORK, L.t("Работа ", "Work ") + i + "/" + wn, WORK_SEC, Z3, ZMAX, 3, zText3()).v(vWork).nx("nx_work"));
            if (i < wn) plan.add(new Phase(Kind.REST, L.t("Отдых", "Rest"), REST_SEC, 0, Z2, 1, zText1()).v(vRest).nx("nx_rest"));
        }
        plan.add(new Phase(Kind.COOL, L.t("Заминка", "Cool-down"), COOL_SEC, 0, Z2, 1, zText1()).v(vCool).nx("nx_cool"));
    }

    void go() {
        if (programOn && paused) { paused = false; say("resume"); return; }
        if (programOn || prepLeft >= 0) return;
        ensureSensors();
        int pr = Plan.run(this); if (pr >= 0) programIdx = pr;
        buildPlan();
        totalSec = 0;
        runName = new SimpleDateFormat("yyyy-MM-dd_HHmmss", Locale.US).format(new Date());
        try {   // журнал фраз рядом с workout_*.csv — что сказано, когда и сыграло ли
            if (plog != null) plog.close();
            plog = new FileWriter(new File(getExternalFilesDir(null), "phrases_" + runName + ".csv"));
            plog.write("sec,time,key,result\n"); plog.flush();
        } catch (Exception e) { plog = null; }
        try { quiet.start(); } catch (Exception ignored) {}   // ПУСК -> «Не беспокоить»
        // проверка вслух и подготовка
        boolean hrOk = System.currentTimeMillis() - lastHrAt < 8000;
        say(hrOk ? "hr_ok" : "hr_none");
        say(FootPod.live ? "foot_ok" : "foot_none");
        hrAnn = true; footAnn = true;
        say("prep");
        prepLeft = PREP_SEC;
        phaseName = L.t("Подготовка", "Get ready"); zoneText = programName(); targetZone = 0;
        resultsOn = false; calcNext();
    }

    // ---------- утренний замер: 12 с «ложись», 3 мин лёжа, пульс покоя и RMSSD -> morning.csv и экран ----------
    static final int MEAS_SEC = 180;
    static volatile boolean measOn = false; static volatile int measPrep = -1, measLeft = 0;
    static volatile String measResult = "";
    final List<Integer> rrs = new ArrayList<>(); final List<Integer> measHr = new ArrayList<>();

    void startMeasure() {
        if (measOn || measPrep >= 0 || programOn) return;
        ensureSensors();
        synchronized (rrs) { rrs.clear(); } measHr.clear(); measResult = "";
        try { quiet.start(true); } catch (Exception ignored) {}   // тишина на замер: проходят только избранные контакты
        say("m_lie"); measPrep = 12; measLeft = MEAS_SEC;
    }

    void skipMeasure() {
        boolean was = measOn || measPrep >= 0;
        measOn = false; measPrep = -1; measLeft = 0;
        try { quiet.stop(); } catch (Exception ignored) {}
        Plan.setMorningDone(this);
        if (was) { q.clear(); say("m_skip"); }
    }

    void measureTick() {
        if (measPrep >= 0) {
            measPrep--;
            if (measPrep == 3) say("c3"); else if (measPrep == 2) say("c2"); else if (measPrep == 1) say("c1");
            else if (measPrep == 0) { say("m_go"); measPrep = -1; measOn = true; measLeft = MEAS_SEC; synchronized (rrs) { rrs.clear(); } }
            return;
        }
        measLeft--;
        if (System.currentTimeMillis() - lastHrAt < 5000) measHr.add(hr);
        if (measLeft == 120) say("m2"); else if (measLeft == 60) say("m1");
        if (measLeft <= 0) finishMeasure();
    }

    void finishMeasure() {
        measOn = false;
        try { quiet.stop(); } catch (Exception ignored) {}
        List<Integer> r; synchronized (rrs) { r = new ArrayList<>(rrs); }
        // чистка: 300–2000 мс и не дальше 20% от предыдущего
        List<Integer> c = new ArrayList<>();
        for (int x : r) if (x >= 300 && x <= 2000 && (c.isEmpty() || Math.abs(x - c.get(c.size() - 1)) <= c.get(c.size() - 1) * 0.2)) c.add(x);
        double sum = 0, sq = 0; int n = 0;
        for (int i = 1; i < c.size(); i++) { double d = c.get(i) - c.get(i - 1); sq += d * d; n++; }
        for (int x : c) sum += x;
        double rmssd = n > 0 ? Math.sqrt(sq / n) : 0, meanRr = c.isEmpty() ? 0 : sum / c.size();
        int restHr = meanRr > 0 ? (int) Math.round(60000 / meanRr) : 0;
        if (restHr == 0 && !measHr.isEmpty()) { int s2 = 0; for (int x : measHr) s2 += x; restHr = s2 / measHr.size(); }
        String when = new SimpleDateFormat("yyyy-MM-dd,HH:mm", Locale.US).format(new Date());
        try (FileWriter w = new FileWriter(new File(getExternalFilesDir(null), "morning.csv"), true)) {
            w.write(when + "," + restHr + "," + String.format(Locale.US, "%.1f", rmssd) + "," + c.size() + "," + r.size() + "\n");
        } catch (Exception ignored) {}
        measResult = String.format(new Locale("ru"), L.t("пульс покоя %d · RMSSD %.0f мс", "resting HR %d · RMSSD %.0f ms"), restHr, rmssd);
        Plan.setMorningDone(this);
        say("m_done");
    }

    void pause() {
        if (!programOn || paused) return;
        paused = true; clearQ("pause"); say("pause");
    }

    void startProgram() {
        programOn = true; paused = false; prepLeft = -1; phaseIdx = -1; totalSec = 0; zoneSec = new int[4];
        hrSum = 0; hrCnt = 0; hrMaxV = 0; workSec = 0; workZ3 = 0; km = 0; kmAny = false; resultsOn = false;
        try {
            String name = runName != null ? runName : new SimpleDateFormat("yyyy-MM-dd_HHmmss", Locale.US).format(new Date());
            log = new FileWriter(new File(getExternalFilesDir(null), "workout_" + name + ".csv"));
            log.write("sec,hr,phase,speed_kmh,cadence,set_kmh\n");
        } catch (Exception e) { log = null; }
        nextPhase();
    }

    final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!alive) return;
            h.postDelayed(this, 1000);
            long now = System.currentTimeMillis();
            boolean hrFresh = now - lastHrAt < 8000;
            sensorState = hrFresh ? L.t("пульс: есть", "HR: OK") : (gatt == null ? L.t("пульс: ищу", "HR: searching") : L.t("пульс: нет сигнала", "HR: no signal"));
            announceSensors(now, hrFresh);

            if (measPrep >= 0 || measOn) { measureTick(); return; }
            if (prepLeft >= 0) {                       // 10 с подготовки после ПУСКА
                prepLeft--;
                phaseLeft = Math.max(prepLeft, 0);
                if (prepLeft == 3) say("c3"); else if (prepLeft == 2) say("c2"); else if (prepLeft == 1) say("c1");
                else if (prepLeft == 0) { say("go"); startProgram(); }
                calcNext();
                return;
            }
            if (!programOn || paused) return;          // на паузе всё стоит и молчит

            Phase p = plan.get(phaseIdx);
            phaseT++; totalSec++;
            int z = hr >= Z3 ? 3 : hr >= Z2 ? 2 : hr >= Z1 ? 1 : 0;
            if (hrFresh) { zoneSec[z]++; hrSum += hr; hrCnt++; hrMaxV = Math.max(hrMaxV, hr); }
            if (p.kind == Kind.WORK) { workSec++; if (hrFresh && z == 3) workZ3++; }
            boolean ff = now - FootPod.lastAt < 5000;
            if (ff && FootPod.speedKmh > 0) {   // дистанция по кроссовку; на беге он завышает ~8% (калибровка 15.11)
                double v = FootPod.speedKmh; if (v > 7) v *= 0.92;
                km += v / 3600; kmAny = true;
            }
            if (log != null) try {
                log.write(totalSec + "," + (hrFresh ? hr : 0) + "," + p.name + "," + (ff ? String.format(Locale.US, "%.1f", FootPod.speedKmh) : "") + "," + (ff ? FootPod.cadence : "") + "," + (p.speed > 0 ? String.format(Locale.US, "%.1f", p.speed) : "") + "\n");
                if (totalSec % 30 == 0) log.flush();
            } catch (Exception ignored) {}
            int left = p.dur - phaseT; phaseLeft = Math.max(left, 0);
            if (left <= 0) { nextPhase(); return; }
            calcNext();

            Phase nx = phaseIdx + 1 < plan.size() ? plan.get(phaseIdx + 1) : null;
            boolean cue = cues(p, nx, left);
            if (cue) lastCueAt = Math.max(lastCueAt, now - 15000);   // подсказку про пульс не говорить сразу поверх отсчёта

            // подсказки по пульсу: отсчёт важнее; в отдыхе молчим; за 25 с до смены этапа тоже молчим
            if (hrFresh && !cue && left > 25 && !speaking() && q.isEmpty()) {
                if (p.kind == Kind.WORK && phaseT > 60) zoneCue(now, p, "push", "ease");
                else if (p.kind == Kind.STEADY && phaseT > 90) zoneCue(now, p, "push2", "ease2");
                else if ((p.kind == Kind.WARM || p.kind == Kind.COOL) && phaseT > 90 && hr > p.hi && now - lastCueAt > 30000) { say("ease1"); lastCueAt = now; }
            }
            if (!hrFresh && now - lastLostSay > 60000) { say("no_hr"); lastLostSay = now; }
            if (footWasLive && !FootPod.live && now - lastFootLostSay > 60000) { say("foot_lost"); lastFootLostSay = now; }
        }
    };

    /** До ПУСКА: один раз «датчик пульса подключён» / «кроссовок подключён», когда каждый появился. */
    void announceSensors(long now, boolean hrFresh) {
        if (hrFresh) { hrLostSince = 0; if (!hrAnn) { hrAnn = true; if (!programOn || !paused) say("hr_ok"); } }
        else if (hrAnn && !programOn && prepLeft < 0) { if (hrLostSince == 0) hrLostSince = now; else if (now - hrLostSince > 15000) hrAnn = false; }
        if (FootPod.live) { footWasLive = true; if (!footAnn) { footAnn = true; if (!paused) say("foot_ok"); } }
        else if (footAnn && !programOn && prepLeft < 0) footAnn = false;
    }

    void zoneCue(long now, Phase p, String low, String high) {
        boolean out = hr < p.lo || hr > p.hi;
        if (out && now - lastCueAt > 20000) { say(hr < p.lo ? low : high); lastCueAt = now; wasOut = true; }
        else if (!out && wasOut && now - lastCueAt > 5000) { say("inzone"); wasOut = false; lastCueAt = now; }
    }

    /**
     * Подсказки по времени.
     * Любая смена этапа: за минуту «осталась минута»; за 20 с «осталось двадцать секунд, далее …, N минут, скорость X»; «три, два, один»; на нуле «ставь X».
     * Работа (зона 3): счёт каждые 30 с от начала, потом «осталась минута», «осталось тридцать секунд».
     * Спокойная основная (зона 2): счёт каждые N минут (plan.json "steady_every_min", по умолчанию 5), на середине «половина, осталось …». Пульс не называю.
     */
    boolean cues(Phase p, Phase nx, int left) {
        int el = phaseT;
        if (left == 60 && p.dur >= 120) { say("rem_60"); return true; }
        if (left == 30 && p.kind == Kind.WORK && p.dur >= 90) { say("rem_30"); return true; }
        if (left == 20) { say(announce("rem_20", nx)); return true; }
        if (left >= 1 && left <= 3) { say("c" + left); return true; }
        if (p.kind == Kind.WORK && left > 60 && el % 30 == 0) { say("t" + el); return true; }
        if (p.kind == Kind.STEADY && left > 60) {
            int half = p.dur / 2;
            if (el == half) { say("half", leftKey(p.dur - el)); return true; }
            int every = Plan.steadyEvery(this) * 60;
            if (every > 0 && el % every == 0 && Math.abs(el - half) > 30) { say("cnt_" + el / 60); return true; }
        }
        return false;
    }

    /** «Осталось двадцать секунд. Далее работа, зона три, три минуты, скорость девять с половиной.» — цельными кусками. */
    String[] announce(String first, Phase nx) {
        if (nx == null) return new String[]{first, "next_end"};
        List<String> k = new ArrayList<>();
        k.add(first); k.add(nx.nx);
        String d = durKey(nx.dur); if (d != null) k.add(d);
        if (nx.speed > 0) { k.add("spd"); k.add(spKey(nx.speed)); }
        return k.toArray(new String[0]);
    }
    /** 180 -> «три минуты,», 90 -> «полторы минуты,», 150 -> «две с половиной минуты,». */
    static String durKey(int s) {
        if (s <= 0 || s > 60 * 60) return null;
        if (s % 60 == 0) return "dur_" + s / 60;
        if (s % 60 == 30) return "dur_" + s / 60 + "h";
        return null;
    }
    /** Сколько осталось на середине: «Осталось семнадцать с половиной минут.» */
    static String leftKey(int s) {
        int m = s / 60, r = s % 60;
        if (r >= 15 && r < 45) return "left_" + m + "h";
        return "left_" + Math.max(1, Math.min(60, r >= 45 ? m + 1 : m));
    }

    void nextPhase() {
        phaseIdx++; phaseT = 0; wasOut = false; lastCueAt = System.currentTimeMillis();
        if (phaseIdx >= plan.size()) { say(cat(new String[]{"end"}, zoneSummary())); finishResults(true); endProgram(); Plan.setRunDone(this); return; }
        Phase p = plan.get(phaseIdx);
        phaseName = p.name; zoneText = p.zoneText; targetZone = p.zone; phaseLeft = p.dur; targetSpeed = p.speed;
        calcNext();
        if (p.kind == Kind.SPEED) { if (phaseIdx == 0) say(programIdx == 3 ? "calib_go" : "test_go"); say("set", spKey(p.speed)); return; }
        if (phaseIdx > 0) {                        // на первом этапе «поехали» уже сказано
            if (p.kind == Kind.WORK) say("work_go");
            else if (p.kind == Kind.REST) say("rest_go");
            else if (p.kind == Kind.COOL) say("cool_go");
            else if (p.kind == Kind.STEADY) say("steady_go");
        }
        if (p.speed > 0) say("set", spKey(p.speed));
    }

    String[] zoneSummary() {
        return new String[]{"sum", "sz3", num(zoneSec[3] / 60), "sz2", num(zoneSec[2] / 60), "sz1", num(zoneSec[1] / 60), "min"};
    }
    static String num(int n) { return "n_" + Math.max(0, Math.min(220, n)); }
    static String[] cat(String[] a, String[] b) { String[] r = new String[a.length + b.length]; System.arraycopy(a, 0, r, 0, a.length); System.arraycopy(b, 0, r, a.length, b.length); return r; }

    // ---------- голос: записанные фразы assets/voice/<ключ>.ogg; если файла нет — синтезатор речи Android (TTS) по тексту из assets/phrases.tsv ----------
    final java.util.ArrayDeque<String> q = new java.util.ArrayDeque<>();
    android.media.MediaPlayer mp; boolean focus = false; int playId = 0;
    android.speech.tts.TextToSpeech tts; boolean ttsReady = false, ttsFailed = false, ttsBusy = false;
    java.util.HashMap<String, String> phrases;

    boolean speaking() { return mp != null || ttsBusy; }

    /** Язык голоса: настройка «auto / ru / en» (кнопка вверху экрана). auto — по языку телефона:
     *  русский — phrases.tsv и voice/, любой другой — английский (phrases_en.tsv, voice_en/). */
    static final String VOICE_PREFS = "voice", VOICE_LANG = "voice_lang";
    static String voiceSetting(Context c) { return c.getSharedPreferences(VOICE_PREFS, MODE_PRIVATE).getString(VOICE_LANG, "auto"); }
    static boolean voiceEn(Context c) {
        String s = voiceSetting(c);
        return "auto".equals(s) ? !"ru".equals(Locale.getDefault().getLanguage()) : "en".equals(s);
    }
    boolean EN; String PHRASES = "phrases.tsv", VOICE_DIR = "voice/"; boolean langSet = false;
    /** Перечитать язык; если сменился — сбросить таблицу фраз и синтезатор, чтобы взять новый язык. */
    void checkLang() {
        boolean en = voiceEn(this);
        if (langSet && en == EN) return;
        langSet = true; EN = en; L.en = en;
        PHRASES = en ? "phrases_en.tsv" : "phrases.tsv"; VOICE_DIR = en ? "voice_en/" : "voice/";
        phrases = null;
        if (tts != null && !ttsBusy) { try { tts.shutdown(); } catch (Exception ignored) {} tts = null; ttsReady = false; }
        ttsFailed = false;
    }

    /** Таблица «ключ -> текст» из assets/phrases.tsv (ключ, табуляция, текст). */
    String phraseText(String key) {
        if (phrases == null) {
            phrases = new java.util.HashMap<>();
            try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(getAssets().open(PHRASES), java.nio.charset.StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    int t = line.indexOf('\t');
                    if (t > 0) phrases.put(line.substring(0, t).trim(), line.substring(t + 1).trim());
                }
            } catch (Exception ignored) {}
        }
        return phrases.get(key);
    }

    void initTts() {
        if (tts != null || ttsFailed) return;
        tts = new android.speech.tts.TextToSpeech(this, status -> {
            if (status != android.speech.tts.TextToSpeech.SUCCESS) { ttsFailed = true; try { tts.shutdown(); } catch (Exception ignored) {} tts = null; h.post(this::playNext); return; }
            int r = tts.setLanguage(EN ? Locale.US : new Locale("ru", "RU"));
            if (r == android.speech.tts.TextToSpeech.LANG_MISSING_DATA || r == android.speech.tts.TextToSpeech.LANG_NOT_SUPPORTED) { ttsFailed = true; }
            else {
                tts.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
                tts.setSpeechRate(1.1f);
                tts.setOnUtteranceProgressListener(new android.speech.tts.UtteranceProgressListener() {
                    @Override public void onStart(String id) {}
                    @Override public void onDone(String id) { h.post(() -> ttsFinished(id, "ok")); }
                    @Override public void onError(String id) { h.post(() -> ttsFinished(id, "error_tts")); }
                });
                ttsReady = true;
            }
            h.post(this::playNext);
        });
    }

    /** Фраза TTS закончилась (id = playId, чтобы запоздавшее событие не сбило следующую фразу). */
    void ttsFinished(String id, String res) {
        if (!ttsBusy || !String.valueOf(playId).equals(id)) return;
        ttsBusy = false;
        plog(ttsKey, res);
        playNext();
    }
    String ttsKey = "";
    String runName; FileWriter plog;
    static final int PHRASE_MAX_MS = 12000;   // фраза не доиграла за 12 с — пропускаю, очередь не застревает

    /** Журнал фраз: sec,time,key,result (ok / skip_call / drop_<почему> / error_<что> / timeout / cut_call). */
    void plog(String k, String res) {
        if (plog == null) return;
        try { plog.write(totalSec + "," + new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()) + "," + k + "," + res + "\n"); plog.flush(); }
        catch (Exception ignored) {}
    }
    void clearQ(String why) { for (String k : q) plog(k, "drop_" + why); q.clear(); }

    void say(String... keys) {
        if (quiet != null && quiet.inCall) { for (String k : keys) plog(k, "skip_call"); return; }   // во время разговора молчу
        lastSaid = String.join(" ", keys);
        if (!speaking() && q.isEmpty()) checkLang();   // язык меняем только между фразами
        for (String k : keys) q.add(k);
        if (!speaking()) h.post(this::playNext);
    }
    android.media.audiofx.LoudnessEnhancer le;
    void playNext() {
        if (speaking()) return;
        if (le != null) { try { le.release(); } catch (Exception ignored) {} le = null; }   // прошлая фраза доиграла
        String k = q.peek();
        if (k == null) { if (focus) { am.abandonAudioFocus(null); focus = false; } return; }
        android.content.res.AssetFileDescriptor fd0 = null;
        try { fd0 = getAssets().openFd(VOICE_DIR + k + ".ogg"); } catch (Exception e) { fd0 = null; }
        if (fd0 == null) {   // записи нет — говорим синтезатором
            if (tts == null && !ttsFailed) { initTts(); return; }   // ключ остаётся в очереди, playNext вызовет сам TTS после готовности
            if (!ttsFailed && !ttsReady) return;
            q.poll();
            String text = ttsFailed ? null : phraseText(k);
            if (text == null || text.isEmpty()) { plog(k, ttsFailed ? "drop_no_tts" : "drop_no_text"); h.post(this::playNext); return; }
            final int tid = ++playId; ttsKey = k; ttsBusy = true;
            try {
                if (!focus && "system".equals(Plan.duck(this))) { am.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK); focus = true; }
                int rc = tts.speak(text, android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, String.valueOf(tid));
                if (rc != android.speech.tts.TextToSpeech.SUCCESS) { ttsBusy = false; plog(k, "error_tts_speak"); h.post(this::playNext); return; }
            } catch (Exception e) { ttsBusy = false; plog(k, "error_" + e.getClass().getSimpleName()); h.post(this::playNext); return; }
            h.postDelayed(() -> {   // страховка: фраза не доиграла за 12 с — пропускаем
                if (ttsBusy && playId == tid) {
                    plog(k, "timeout");
                    try { tts.stop(); } catch (Exception ignored) {}
                    ttsBusy = false; playNext();
                }
            }, PHRASE_MAX_MS);
            return;
        }
        q.poll();
        final int id = ++playId;
        try {
            // музыку по умолчанию не приглушаем (сильное приглушение портит ощущение, голос и так слышно);
            // старое приглушение можно вернуть в plan.json: "duck": "system".
            if (!focus && "system".equals(Plan.duck(this))) { am.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK); focus = true; }
            android.content.res.AssetFileDescriptor fd = fd0;
            mp = new android.media.MediaPlayer();
            mp.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
            mp.setDataSource(fd.getFileDescriptor(), fd.getStartOffset(), fd.getLength()); fd.close();
            mp.setOnCompletionListener(m -> { if (id == playId) plog(k, "ok"); m.release(); if (mp == m) mp = null; h.post(this::playNext); });
            mp.setOnErrorListener((m, a, b) -> { plog(k, "error_" + a + "_" + b); m.release(); if (mp == m) mp = null; h.post(this::playNext); return true; });
            mp.prepare();
            // Голос может тонуть в музыке: когда музыка играет и приглушения нет —
            // поднимаю громкость фразы LoudnessEnhancer'ом (с ограничителем); без музыки — как есть.
            if (!focus && am.isMusicActive()) {
                int g = Plan.boost(this);
                if (g > 0) {
                    try {
                        le = new android.media.audiofx.LoudnessEnhancer(mp.getAudioSessionId());
                        le.setTargetGain(g); le.setEnabled(true);
                    } catch (Exception e) { plog(k, "boost_" + e.getClass().getSimpleName()); le = null; }
                }
            }
            mp.start();
            final android.media.MediaPlayer mine = mp;
            h.postDelayed(() -> {
                if (id == playId && mp == mine) {
                    plog(k, "timeout");
                    try { mine.stop(); } catch (Exception ignored) {}
                    try { mine.release(); } catch (Exception ignored) {}
                    mp = null; playNext();
                }
            }, PHRASE_MAX_MS);
        } catch (Exception e) {
            plog(k, "error_" + e.getClass().getSimpleName());
            try { if (mp != null) mp.release(); } catch (Exception ignored) {}
            mp = null; h.post(this::playNext);
        }
    }

    // ---------- Bluetooth: нагрудный датчик пульса (стандартная служба Heart Rate 0x180D, например Polar H7/H10) ----------
    BluetoothLeScanner hrScanner; ScanCallback hrScan;

    SharedPreferences prefs() { return getSharedPreferences(PREFS, MODE_PRIVATE); }

    /** Подключение: по запомненному адресу, а если он не отвечает (3 неудачи подряд) или адреса нет — поиск по службе 0x180D. */
    void connect() {
        if (!alive) return;
        if (gatt != null || hrScan != null) return;   // уже подключаемся или ищем
        BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter ad = bm.getAdapter();
        if (ad == null || !ad.isEnabled()) { sensorState = L.t("Bluetooth выключен", "Bluetooth is off"); h.postDelayed(this::connect, 3000); return; }
        String addr = prefs().getString(PREF_HR_ADDR, null);
        if (addr != null && connectFails >= 3) { prefs().edit().remove(PREF_HR_ADDR).apply(); addr = null; connectFails = 0; }
        try {
            if (addr != null) {
                gatt = ad.getRemoteDevice(addr).connectGatt(this, false, gcb, BluetoothDevice.TRANSPORT_LE);
                return;
            }
            hrScanner = ad.getBluetoothLeScanner();
            if (hrScanner == null) { h.postDelayed(this::connect, 3000); return; }
            hrScan = new ScanCallback() {
                @Override public void onScanResult(int type, ScanResult r) {
                    if (hrScan != this || !looksLikeHrSensor(r)) return;
                    stopHrScan();
                    BluetoothDevice dev = r.getDevice();
                    prefs().edit().putString(PREF_HR_ADDR, dev.getAddress()).apply();   // запоминаем: в следующий раз без поиска
                    connectFails = 0;
                    try { gatt = dev.connectGatt(CoachService.this, false, gcb, BluetoothDevice.TRANSPORT_LE); }
                    catch (Exception e) { retry(); }
                }
                @Override public void onScanFailed(int errorCode) { stopHrScan(); h.postDelayed(CoachService.this::connect, 5000); }
            };
            // Без фильтра: на части телефонов (проверено на Redmi Note 8 Pro, MediaTek) аппаратный фильтр по службе 0x180D
            // не находит Polar H7, хотя датчик в эфире. Поэтому слушаем всё и отбираем датчик сами (looksLikeHrSensor).
            hrScanner.startScan(null, new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), hrScan);
        } catch (Exception e) {   // обычно нет разрешений на поиск: пробуем снова, пока их не выдадут
            hrScan = null; sensorState = L.t("пульс: нужны разрешения", "HR: permissions needed");
            h.postDelayed(this::connect, 3000);
        }
    }

    /** Датчик пульса: в рекламе есть служба 0x180D, или имя как у нагрудных датчиков (Polar H7/H9/H10, «HRM», «Heart»). */
    static boolean looksLikeHrSensor(ScanResult r) {
        android.bluetooth.le.ScanRecord rec = r.getScanRecord();
        if (rec != null && rec.getServiceUuids() != null && rec.getServiceUuids().contains(new ParcelUuid(HR_SERVICE))) return true;
        String name = rec != null ? rec.getDeviceName() : null;
        if (name == null) { try { name = r.getDevice().getName(); } catch (SecurityException ignored) {} }
        if (name == null) return false;
        String n = name.toLowerCase(java.util.Locale.ROOT);
        return n.startsWith("polar h") || n.contains("hrm") || n.contains("heart");
    }

    void stopHrScan() {
        try { if (hrScanner != null && hrScan != null) hrScanner.stopScan(hrScan); } catch (Exception ignored) {}
        hrScan = null;
    }

    void retry() { if (alive) { connectFails++; h.postDelayed(this::connect, 3000); } }

    final BluetoothGattCallback gcb = new BluetoothGattCallback() {
        @Override public void onConnectionStateChange(BluetoothGatt g, int status, int state) {
            if (state == BluetoothProfile.STATE_CONNECTED) g.discoverServices();
            else if (state == BluetoothProfile.STATE_DISCONNECTED) {
                try { g.close(); } catch (Exception ignored) {}
                if (g == gatt) gatt = null;
                h.post(CoachService.this::retry);
            }
        }
        @Override public void onServicesDiscovered(BluetoothGatt g, int status) {
            if (g.getService(HR_SERVICE) == null) return;
            BluetoothGattCharacteristic c = g.getService(HR_SERVICE).getCharacteristic(HR_CHAR);
            g.setCharacteristicNotification(c, true);
            BluetoothGattDescriptor d = c.getDescriptor(CCCD);
            d.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
            g.writeDescriptor(d);
            connectFails = 0;
        }
        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
            byte[] v = c.getValue();
            if (v == null || v.length < 2) return;
            int f = v[0] & 0xff;
            int val = (f & 1) == 0 ? (v[1] & 0xff) : ((v[1] & 0xff) | ((v[2] & 0xff) << 8));
            if (val > 0) { hr = val; lastHrAt = System.currentTimeMillis(); }
            if (measOn && (f & 0x10) != 0) {   // промежутки между ударами (1/1024 с) — для утреннего замера
                int i = (f & 1) == 0 ? 2 : 3;
                if ((f & 0x08) != 0) i += 2;
                while (i + 1 < v.length) { int rr = (v[i] & 0xff) | ((v[i + 1] & 0xff) << 8); synchronized (rrs) { rrs.add(rr * 1000 / 1024); } i += 2; }
            }
        }
    };

    // ---------- служба ----------
    void startFg() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel("coach", L.t("Тренер", "PulseCoach"), NotificationManager.IMPORTANCE_LOW));
            b = new Notification.Builder(this, "coach");
        } else b = new Notification.Builder(this);
        b.setContentTitle(L.t("Тренер", "PulseCoach")).setContentText(L.t("Датчики на связи", "Sensors connected")).setSmallIcon(android.R.drawable.ic_media_play).setOngoing(true);
        startForeground(1, b.build());
    }

    static void selectNext() {
        if (programOn) return;
        programIdx = (programIdx + 1) % PROGRAMS.length;
        phaseName = programName();
    }

    void endProgram() {
        programOn = false; paused = false; prepLeft = -1; targetSpeed = 0; autoPaused = false;
        try { if (quiet != null) quiet.stop(); } catch (Exception ignored) {}   // всё как было
        phaseName = L.t("Тренировка окончена", "Workout finished"); zoneText = ""; targetZone = 0; phaseLeft = 0;
        try { if (log != null) { log.flush(); log.close(); } } catch (Exception ignored) {}
        log = null;
    }

    /** СТОП: итог голосом (если тренировка шла), «стоп тренировки» кроссовку, отключение датчиков. */
    void stopAll() {
        boolean ran = programOn || prepLeft >= 0;   // бег засчитан, только если был ПУСК
        if (programOn) { clearQ("stop"); say(cat(new String[]{"stop"}, zoneSummary())); finishResults(false); }
        if (measOn || measPrep >= 0) { measOn = false; measPrep = -1; }
        endProgram();
        try { if (quiet != null) quiet.stop(); } catch (Exception ignored) {}
        if (ran) Plan.setRunDone(this);
        sensorsOn = false;
        prepLeft = -1;
        alive = false;
        h.removeCallbacks(tick);
        stopHrScan();
        try { if (gatt != null) { gatt.disconnect(); gatt.close(); } } catch (Exception ignored) {}
        gatt = null; sensorState = L.t("пульс: отключён", "HR: disconnected");
        try { if (foot != null) foot.stop(); } catch (Exception ignored) {}
        foot = null;
        try { if (wl != null && wl.isHeld()) wl.release(); } catch (Exception ignored) {}
        h.postDelayed(() -> { if (!alive) { stopForeground(true); stopSelf(); } }, 12000);
    }

    @Override public void onDestroy() {
        alive = false;
        stopHrScan();
        try { if (tts != null) { tts.stop(); tts.shutdown(); } } catch (Exception ignored) {}
        tts = null; ttsReady = false; ttsBusy = false;
        super.onDestroy();
    }
}
