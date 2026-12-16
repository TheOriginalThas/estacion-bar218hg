package es.bar218hg.estacion;

import java.util.UUID;

/** Estado en vivo de la estacion, alimentado por las tramas BLE. */
public class StationState {

    public static class Slot {
        public float temp = Float.NaN, hum = Float.NaN;
        public float tMin = Float.NaN, tMax = Float.NaN;
        public float hMin = Float.NaN, hMax = Float.NaN;
        public long updatedAt = 0;
        public boolean hasData() {
            return !Float.isNaN(temp) || !Float.isNaN(hum);
        }
    }

    /** 0 = interior, 1..11 = canales remotos. */
    public final Slot[] slots = new Slot[12];

    // Presion
    public float pressure = Float.NaN;
    public float pressureCorrLe = Float.NaN;
    public float pressureCorrBe = Float.NaN;
    public int altitude = Integer.MIN_VALUE;
    public int forecast = -1;
    public long pressureAt = 0;

    // Device info
    public int indoorCaps = -1;          // bitmask crudo
    public int registeredMask = 0;
    public int linkMask = 0;
    public int batteryMask = 0;
    public long deviceInfoAt = 0;

    // Estandar
    public String model, firmware, hardware, manufacturer;
    public int batteryLevel = -1;
    public long batteryAt = 0;

    // Min/max pendientes de la trama tipo 2, por grupo (base 0/4/8)
    private final float[][] pending = new float[3][12]; // tMax0,tMin0,... hMin2,hMax3,hMin3
    private final boolean[] pendingValid = new boolean[3];

    public StationState() {
        for (int i = 0; i < slots.length; i++) slots[i] = new Slot();
    }

    /** v4.4: limpiar todo al cambiar de sesion/estacion, para no
     *  reaplicar min/max ni datos de la sesion anterior. */
    public void reset() {
        for (int i = 0; i < slots.length; i++) slots[i] = new Slot();
        pressure = Float.NaN;
        pressureCorrLe = Float.NaN;
        pressureCorrBe = Float.NaN;
        altitude = Integer.MIN_VALUE;
        forecast = -1;
        pressureAt = 0;
        indoorCaps = -1;
        registeredMask = 0;
        linkMask = 0;
        batteryMask = 0;
        deviceInfoAt = 0;
        model = firmware = hardware = manufacturer = null;
        batteryLevel = -1;
        batteryAt = 0;
        for (int g = 0; g < pending.length; g++) {
            java.util.Arrays.fill(pending[g], Float.NaN);
            pendingValid[g] = false;
        }
    }

    public boolean mainBatteryLow() {
        return indoorCaps >= 0 && (indoorCaps & 0x80) != 0;
    }

    /** Bit de sensor remoto: canal 1..10 -> bit canal-1. */
    public boolean sensorRegistered(int channel) {
        if (channel < 1 || channel > 10) return false;
        return (registeredMask & (1 << (channel - 1))) != 0;
    }

    /** true = registrado pero sin datos recientes (>15 min segun la original). */
    public boolean sensorStale(int channel) {
        if (channel < 1 || channel > 10) return false;
        return (linkMask & (1 << (channel - 1))) != 0;
    }

    /** Caducidad en vivo (v4.7): >15 min = sin dato reciente. */
    public static final long RECENT_MS = 15L * 60000L;

    /**
     * Dato reciente de verdad: hay valor, llego hace <=15 min y la
     * estacion no lo marca sin enlace (sensorStale). Antes hielo,
     * prevision y cabecera ignoraban sensorStale y usaban 10 min.
     */
    public boolean sensorRecent(int channel, long nowMs) {
        if (channel < 0 || channel >= slots.length) return false;
        Slot s = slots[channel];
        return s.hasData() && s.updatedAt > 0
                && nowMs - s.updatedAt <= RECENT_MS
                && nowMs >= s.updatedAt
                && !sensorStale(channel);
    }

    /** Presion reciente de verdad (<=15 min). */
    public boolean pressureRecent(long nowMs) {
        return !Float.isNaN(pressure) && pressureAt > 0
                && nowMs - pressureAt <= RECENT_MS
                && nowMs >= pressureAt;
    }

    public boolean sensorBatteryLow(int channel) {
        if (channel < 1 || channel > 10) return false;
        return (batteryMask & (1 << (channel - 1))) != 0;
    }

    /** Procesa una notificacion. Devuelve true si era una trama conocida. */
    public boolean onFrame(UUID uuid, byte[] b) {
        if (b == null) return false;
        if (uuid.equals(Protocol.DEVICE_INFO)) return onDeviceInfo(b);
        if (uuid.equals(Protocol.PRESSURE)) return onPressure(b);
        if (uuid.equals(Protocol.TH_INDOOR_CH1_3)) return onTh(0, b);
        if (uuid.equals(Protocol.TH_CH4_7)) return onTh(4, b);
        if (uuid.equals(Protocol.TH_CH8_11)) return onTh(8, b);
        if (uuid.equals(Protocol.BATTERY) && b.length >= 1) {
            int v = b[0] & 0xFF;
            batteryLevel = v <= 100 ? v : -1;
            batteryAt = System.currentTimeMillis();
            return true;
        }
        return false;
    }

    private boolean onDeviceInfo(byte[] b) {
        if (b.length < 8) return false;
        indoorCaps = b[1] & 0xFF;
        registeredMask = Protocol.u16le(b, 2);
        linkMask = Protocol.u16le(b, 4);
        batteryMask = Protocol.u16le(b, 6);
        deviceInfoAt = System.currentTimeMillis();
        return true;
    }

    private boolean onPressure(byte[] b) {
        if (b.length < 7) return false;
        pressure = Protocol.decodePressureLe(b, 0);
        pressureCorrLe = Protocol.decodePressureLe(b, 2);
        pressureCorrBe = Protocol.decodePressureBe(b, 2);
        altitude = Protocol.i16le(b, 4);
        forecast = b[6] & 0xFF;
        if (!Float.isNaN(pressure)) {
            pressureAt = System.currentTimeMillis();
        }
        return true;
    }

    private boolean onTh(int base, byte[] b) {
        if (b.length != 20) return false;
        int group = base / 4;
        int type = b[0] & 0x7F;
        boolean last = (b[0] & 0x80) != 0;
        if (type == 2) {
            // Min/max: humedad slot2 min, slot3 max/min + temp max/min de los 4 slots
            float[] p = pending[group];
            p[0] = Protocol.decodeHum(b, 1);   // hMin slot2
            p[1] = Protocol.decodeHum(b, 2);   // hMax slot3
            p[2] = Protocol.decodeHum(b, 3);   // hMin slot3
            for (int i = 0; i < 4; i++) {
                p[3 + i * 2] = Protocol.decodeTemp(b, 4 + i * 4);     // tMax slot i
                p[4 + i * 2] = Protocol.decodeTemp(b, 6 + i * 4);     // tMin slot i
            }
            pendingValid[group] = true;
            applyPending(base, group);
            return true;
        }
        if (type == 1) {
            long now = System.currentTimeMillis();
            for (int i = 0; i < 4; i++) {
                Slot s = slots[base + i];
                s.temp = Protocol.decodeTemp(b, 1 + i * 2);
                s.hum = Protocol.decodeHum(b, 9 + i);
                if (!Float.isNaN(s.temp) || !Float.isNaN(s.hum)) {
                    s.updatedAt = now;
                }
            }
            // Humedad min/max parcial en esta trama
            slots[base].hMax = Protocol.decodeHum(b, 15);
            slots[base].hMin = Protocol.decodeHum(b, 16);
            slots[base + 1].hMax = Protocol.decodeHum(b, 17);
            slots[base + 1].hMin = Protocol.decodeHum(b, 18);
            slots[base + 2].hMax = Protocol.decodeHum(b, 19);
            if (pendingValid[group]) applyPending(base, group);
            return last || true;
        }
        return false;
    }

    private void applyPending(int base, int group) {
        float[] p = pending[group];
        slots[base + 2].hMin = p[0];
        slots[base + 3].hMax = p[1];
        slots[base + 3].hMin = p[2];
        for (int i = 0; i < 4; i++) {
            slots[base + i].tMax = p[3 + i * 2];
            slots[base + i].tMin = p[4 + i * 2];
        }
    }
}
