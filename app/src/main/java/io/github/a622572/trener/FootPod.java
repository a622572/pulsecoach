package io.github.a622572.trener;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.UUID;

/**
 * Необязательный датчик в кроссовке Under Armour HOVR («UA FP …», чип Atlas); протокол неофициальный.
 * Ищется по имени устройства, найденный адрес запоминается. Будится так же, как это делает OmniBandBridge: время -> 21a54001, «старт тренировки» 0x01 -> 21a54201,
 * затем уведомления «расширенной скорости» 21a59001 (17 байт: скорость u16/256 м/с с байта 1, каденс байт 3).
 */
public class FootPod {
    static final String TAG = "TrenerFoot";
    static UUID ua(int n) { return UUID.fromString(String.format("21a5%04x-4c86-11e2-bcfd-0800200c9a66", n)); }
    static final UUID S_TIME = ua(0x4000), C_TIME = ua(0x4001);
    static final UUID S_START = ua(0x4200), C_START = ua(0x4201);
    static final UUID S_ADV = ua(0x9000), C_ADV = ua(0x9001);
    static final String PREFS = "foot", PREF_ADDR = "addr";
    static final UUID CCCD =UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    static volatile String state = L.t("кроссовок: не ищу", "foot pod: off");
    static volatile float speedKmh = 0; static volatile int cadence = 0; static volatile long lastAt = 0;
    static volatile String raw = "";
    static volatile boolean live = false; // уведомления скорости включены

    final Context ctx; final Handler h = new Handler(Looper.getMainLooper());
    BluetoothGatt gatt; BluetoothLeScanner scanner; ScanCallback scb; boolean on = false; int step = 0;
    FileWriter log;
    int fails = 0;   // подряд неудачных подключений по сохранённому адресу

    FootPod(Context c) { ctx = c; }

    String savedAddr() { return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(PREF_ADDR, null); }
    void saveAddr(String a) { ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(PREF_ADDR, a).apply(); }
    void forgetAddr() { ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(PREF_ADDR).apply(); }

    void start() {
        on = true;
        try {
            String name = new SimpleDateFormat("yyyy-MM-dd_HHmmss", Locale.US).format(new Date());
            log = new FileWriter(new File(ctx.getExternalFilesDir(null), "foot_" + name + ".log"));
        } catch (Exception e) { log = null; }
        scan();
    }

    void stop() {
        on = false; live = false;
        try { if (scanner != null && scb != null) scanner.stopScan(scb); } catch (Exception ignored) {}
        final BluetoothGatt g = gatt; gatt = null;
        if (g != null) {   // как OmniBandBridge: сначала «стоп тренировки» (0 в 21a54201), потом отключение
            try { step = 9; write(g, S_START, C_START, new byte[]{0}); } catch (Exception ignored) {}
            h.postDelayed(() -> { try { g.disconnect(); g.close(); } catch (Exception ignored) {} }, 800);
        }
        state = L.t("кроссовок: отключён", "foot pod: disconnected");
        try { if (log != null) { log.flush(); log.close(); } } catch (Exception ignored) {}
        log = null;
    }

    void w(String s) {
        Log.i(TAG, s);
        if (log != null) try { log.write(System.currentTimeMillis() / 1000 + " " + s + "\n"); log.flush(); } catch (Exception ignored) {}
    }

    void scan() {
        if (!on) return;
        try {
            BluetoothManager bm = (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE);
            BluetoothAdapter ad = bm.getAdapter();
            if (ad == null || !ad.isEnabled()) { state = L.t("кроссовок: Bluetooth выключен", "foot pod: Bluetooth is off"); h.postDelayed(this::scan, 5000); return; }
            String addr = savedAddr();
            if (addr != null && fails < 3) {   // адрес уже известен: подключаемся напрямую
                state = L.t("кроссовок: ищу (потопай)", "foot pod: searching (stomp)");
                w("connect " + addr);
                step = 0; fails++;
                gatt = ad.getRemoteDevice(addr).connectGatt(ctx, false, cb, BluetoothDevice.TRANSPORT_LE);
                return;
            }
            if (addr != null) { forgetAddr(); fails = 0; }   // не отвечает — ищем заново по имени
            scanner = ad.getBluetoothLeScanner();
            state = L.t("кроссовок: ищу (потопай)", "foot pod: searching (stomp)");
            w("scan start");
            scb = new ScanCallback() {
                @Override public void onScanResult(int t, ScanResult r) {
                    String n = r.getDevice().getName();
                    if (n == null && r.getScanRecord() != null) n = r.getScanRecord().getDeviceName();
                    if (n != null && n.startsWith("UA FP")) {
                        try { scanner.stopScan(this); } catch (Exception ignored) {}
                        scb = null;
                        w("found " + n + " " + r.getDevice().getAddress() + " rssi=" + r.getRssi());
                        state = L.t("кроссовок: подключаюсь", "foot pod: connecting");
                        step = 0; saveAddr(r.getDevice().getAddress()); fails = 0;
                        gatt = r.getDevice().connectGatt(ctx, false, cb, BluetoothDevice.TRANSPORT_LE);
                    }
                }
            };
            scanner.startScan(scb);
            h.postDelayed(() -> {   // перезапуск поиска каждые 30 с, пока не нашли
                if (on && gatt == null && scb != null) { try { scanner.stopScan(scb); } catch (Exception ignored) {} scb = null; scan(); }
            }, 30000);
        } catch (Exception e) { w("scan error " + e); h.postDelayed(this::scan, 5000); }
    }

    boolean write(BluetoothGatt g, UUID s, UUID c, byte[] v) {
        BluetoothGattService sv = g.getService(s);
        BluetoothGattCharacteristic ch = sv != null ? sv.getCharacteristic(c) : null;
        if (ch == null) { w("no char " + c); return false; }
        ch.setValue(v);
        ch.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
        boolean ok = g.writeCharacteristic(ch);
        w("write " + c.toString().substring(4, 8) + " ok=" + ok);
        return ok;
    }

    final BluetoothGattCallback cb = new BluetoothGattCallback() {
        @Override public void onConnectionStateChange(BluetoothGatt g, int status, int st) {
            w("conn status=" + status + " state=" + st);
            if (st == BluetoothProfile.STATE_CONNECTED) { state = L.t("кроссовок: подключён", "foot pod: connected"); g.discoverServices(); }
            else if (st == BluetoothProfile.STATE_DISCONNECTED) {
                try { g.close(); } catch (Exception ignored) {}
                live = false;
                if (g == gatt) gatt = null;
                if (!on) return;
                state = L.t("кроссовок: ищу (потопай)", "foot pod: searching (stomp)");
                h.postDelayed(FootPod.this::scan, 2000);
            }
        }
        @Override public void onServicesDiscovered(BluetoothGatt g, int status) {
            w("services status=" + status);
            int t = (int) (System.currentTimeMillis() / 1000);
            step = 1;
            if (!write(g, S_TIME, C_TIME, new byte[]{(byte) t, (byte) (t >> 8), (byte) (t >> 16), (byte) (t >> 24)})) {
                step = 2; write(g, S_START, C_START, new byte[]{1});
            }
        }
        @Override public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            w("written " + c.getUuid().toString().substring(4, 8) + " status=" + status);
            if (step == 9) return;
            if (step == 1) { step = 2; write(g, S_START, C_START, new byte[]{1}); }
            else if (step == 2) {
                step = 3;
                BluetoothGattService sv = g.getService(S_ADV);
                BluetoothGattCharacteristic ch = sv != null ? sv.getCharacteristic(C_ADV) : null;
                if (ch == null) { w("no adv char"); state = L.t("кроссовок: нет канала скорости", "foot pod: no speed channel"); return; }
                g.setCharacteristicNotification(ch, true);
                BluetoothGattDescriptor d = ch.getDescriptor(CCCD);
                d.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                g.writeDescriptor(d);
            }
        }
        @Override public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
            w("notify on status=" + status);
            live = status == 0;
            if (live) fails = 0;
            state = live ? L.t("кроссовок: есть", "foot pod: OK") : L.t("кроссовок: ошибка", "foot pod: error");
        }
        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
            byte[] v = c.getValue();
            if (v == null) return;
            StringBuilder sb = new StringBuilder();
            for (byte b : v) sb.append(String.format("%02x", b & 0xff));
            raw = sb.toString();
            if (v.length >= 4) {
                speedKmh = ((v[1] & 0xff) | ((v[2] & 0xff) << 8)) / 256f * 3.6f;
                cadence = v[3] & 0xff;
                lastAt = System.currentTimeMillis();
            }
            w("adv " + raw + String.format(Locale.US, " v=%.1f cad=%d", speedKmh, cadence));
        }
    };
}
