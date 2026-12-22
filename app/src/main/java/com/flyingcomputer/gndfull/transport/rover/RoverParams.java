package com.flyingcomputer.gndfull.transport.rover;

import com.flyingcomputer.gndfull.transport.msp.MspV2;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Stable rover_sample parameter IDs and MSP v2 wire format (params.hpp, protocol.hpp). */
public final class RoverParams {
    public static final int GET = 0x4210;
    public static final int SET = 0x4211;
    public static final int SAVE = 0x4212;
    private static final Map<String, Integer> IDS;
    static {
        Map<String, Integer> params = new LinkedHashMap<>();
        params.put("servo_min_us", 1);
        params.put("servo_center_us", 2);
        params.put("servo_max_us", 3);
        params.put("servo_reverse", 4);
        params.put("servo_hz", 5);
        params.put("steer_max_deg", 6);
        params.put("wheelbase_m", 7);
        params.put("mode", 8);
        params.put("rate_max_dps", 9);
        params.put("a_lat_max", 10);
        params.put("expo", 11);
        params.put("kp", 12);
        params.put("ki", 13);
        params.put("kff", 14);
        params.put("blend_v0", 15);
        params.put("blend_v1", 16);
        params.put("gyro_lpf_hz", 17);
        params.put("imu_yaw_sign", 18);
        params.put("hold_kp", 19);
        params.put("bts_enabled", 20);
        params.put("bts_pwm_hz", 21);
        params.put("thr_max_fwd", 22);
        params.put("thr_max_rev", 23);
        params.put("thr_slew_ms", 24);
        params.put("thr_deadband", 25);
        params.put("rev_mode", 26);
        params.put("brake_pct", 27);
        params.put("i_max_a", 28);
        params.put("top_speed_mps", 29);
        params.put("tau_v_s", 30);
        params.put("is_div", 31);
        params.put("is_r_ohm", 32);
        params.put("vbus_div", 33);
        params.put("failsafe_ms", 40);
        params.put("telem_hz", 41);
        params.put("mag_off_x", 50);
        params.put("mag_off_y", 51);
        params.put("mag_off_z", 52);
        params.put("ch2_failsafe", 53);
        params.put("ch3_failsafe", 54);
        params.put("imu_enabled", 55);
        params.put("motor_reverse", 56);
        params.put("thr_min", 57);
        params.put("steer_limit", 58);
        IDS = Collections.unmodifiableMap(params);
    }
    private RoverParams() {}
    public static Map<String, Integer> ids() { return IDS; }

    public record Request(int function, String name, int id, byte[] payload) {
        public byte[] wire() {
            return MspV2.encode(MspV2.TO_ROVER, function, payload);
        }
        /** Ignore unrelated frames, including a late reply for another parameter. */
        public boolean matches(MspV2.Frame frame) {
            if (frame.function() != function
                    || (frame.direction() != MspV2.FROM_ROVER && frame.direction() != '!')) {
                return false;
            }
            byte[] p = frame.payload();
            if (function == SAVE) return p.length == 1 || frame.direction() == '!';
            return p.length > 0 && (p[0] & 0xff) == id;
        }
        public String reply(MspV2.Frame frame) {
            if (!matches(frame)) throw new IllegalArgumentException("unrelated MSP reply");
            if (frame.direction() == '!') return "! rover rejected " + name;
            byte[] p = frame.payload();
            if (function == SAVE) {
                return p.length == 1 && p[0] == 1 ? "ok (saved to NVS)" : "! save failed";
            }
            if (p.length != 5) return "! malformed parameter reply";
            float applied = ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN).getFloat(1);
            return Float.isFinite(applied) ? name + "=" + Float.toString(applied) : "! invalid parameter reply";
        }
    }

    public static Request parse(String line) {
        String[] words = line.trim().split("\\s+");
        if (words.length == 1 && words[0].equals("save")) {
            return new Request(SAVE, "save", 0, new byte[0]);
        }
        boolean get = words.length == 2 && words[0].equals("get");
        boolean set = words.length == 3 && words[0].equals("set");
        if (!get && !set) throw new IllegalArgumentException("get <name> | set <name> <value> | save");
        Integer id = IDS.get(words[1]);
        if (id == null) throw new IllegalArgumentException("unknown parameter: " + words[1]);
        if (get) return new Request(GET, words[1], id, new byte[] {id.byteValue()});
        float v = Float.parseFloat(words[2]);
        if (!Float.isFinite(v)) throw new IllegalArgumentException("value must be finite");
        byte[] p = ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN)
                .put(id.byteValue()).putFloat(v).array();
        return new Request(SET, words[1], id, p);
    }
}
