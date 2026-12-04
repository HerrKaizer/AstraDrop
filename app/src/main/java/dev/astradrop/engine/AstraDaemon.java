package dev.astradrop.engine;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * AstraDrop's SolEngine: a small shell-user (uid 2000) process started once over Wireless
 * debugging. It switches NFC, which normal apps can't, and turns it back off if AstraDrop dies.
 *
 * Lives side by side with SolCube's engine: its own process name ("astradrop_engine"), its own port
 * (127.0.0.1:47331), its own secret. It never touches other processes or Wireless debugging.
 *
 * Protocol (one command per connection): engine sends a random nonce line; the app answers
 * "COMMAND args HMAC" where HMAC = HmacSHA256(secret, nonce + " " + "COMMAND args"); engine replies
 * one line. Commands: PING, NFC 1|0, STATE, HOTSPOT 1|0, HOTINFO, WIFINAME, WATCH pid, UNWATCH,
 * A11Y component, PERMS, KEEP 1|0, SHUTDOWN.
 *
 * The hotspot is the user's own (named after the phone, remembered by the iPhone), switched through
 * the tethering service with the shell's TETHER_PRIVILEGED permission. Like NFC, it goes back off
 * when AstraDrop closes, but only if the engine was the one that turned it on.
 */
public final class AstraDaemon {
    public static final int PORT = 47331;
    public static final String NAME = "astradrop_engine";
    private static final String TAG = "AstraDrop.eng";
    private static final String PKG = "dev.astradrop";

    private final String secret;
    private final String apk;
    private final int version;
    private volatile boolean stop;
    private volatile int watchPid;
    /** We switched the hotspot on: switch it off again when AstraDrop goes. */
    private volatile boolean hotOwned;
    /** We switched Bluetooth on: switch it off again when AstraDrop goes. */
    private volatile boolean btOwned;
    private ServerSocket server;
    /** KEEP 1: paired devices can wake AstraDrop, so its listener must survive being swiped away. */
    private volatile boolean keep = new File(KEEP_FILE).exists();
    private static final String KEEP_FILE = "/data/local/tmp/astradrop_keep";
    private static final String A11Y = PKG + "/" + PKG + ".AstraDropA11y";

    private AstraDaemon(String secret, String apk) {
        this.secret = secret;
        this.apk = apk;
        this.version = versionOf(apk);
    }

    /** args: secret, apk path. Must match Engine.versionOf in the app. */
    public static int versionOf(String apk) { return apk.hashCode() & 0x7fffffff; }

    public static void main(String[] args) {
        if (args.length < 2) System.exit(2);
        AstraDaemon d = new AstraDaemon(args[0], args[1]);
        String ping = ask(d.secret, "PING");
        if (ping != null && ping.equals("ok " + d.version)) { log("already running"); System.exit(0); }
        if (ping != null) {
            ask(d.secret, "SHUTDOWN");
            long until = System.currentTimeMillis() + 2500;
            while (System.currentTimeMillis() < until && ask(d.secret, "PING") != null) sleep(100);
        }
        killStale();
        try {
            d.server = new ServerSocket();
            d.server.setReuseAddress(true);
            d.server.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), PORT), 8);
        } catch (Exception e) {
            log("port busy: " + e);
            System.exit(3);
        }
        // lets the app keep its pairing alive and switch Wireless debugging on for the next start
        exec("pm", "grant", PKG, "android.permission.WRITE_SECURE_SETTINGS");
        d.restorePendingBand();
        d.startWatchers();
        log("engine v" + d.version + " up");
        d.serve();
        System.exit(0);
    }

    // ------------------------------------------------------------------ server

    private void serve() {
        while (!stop) {
            final Socket s;
            try { s = server.accept(); } catch (Exception e) { if (stop) break; continue; }
            Thread t = new Thread(() -> handle(s), "conn");
            t.setDaemon(true);
            t.start();
        }
    }

    private void handle(Socket s) {
        try (Socket sock = s) {
            sock.setSoTimeout(5000);
            OutputStream out = sock.getOutputStream();
            BufferedReader in = new BufferedReader(new InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8));
            String nonce = nonce();
            out.write((nonce + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
            String line = in.readLine();
            if (line == null) return;
            int sp = line.lastIndexOf(' ');
            if (sp <= 0) return;
            String cmd = line.substring(0, sp);
            String mac = line.substring(sp + 1);
            if (!MessageDigest.isEqual(mac.getBytes(StandardCharsets.UTF_8),
                    mac(secret, nonce + " " + cmd).getBytes(StandardCharsets.UTF_8))) {
                out.write("denied\n".getBytes(StandardCharsets.UTF_8));
                return;
            }
            String reply = run(cmd);
            out.write((reply + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
            if (stop) { try { server.close(); } catch (Exception ignored) {} }
        } catch (Exception ignored) {
        }
    }

    private String run(String cmd) {
        String[] p = cmd.split(" ", 2);
        String arg = p.length > 1 ? p[1] : "";
        switch (p[0]) {
            case "PING": return "ok " + version;
            case "NFC": return "ok " + setNfc(arg.equals("1"));
            case "WIFI": return "ok " + setRadio("wifi", arg.equals("1"));
            case "BT": return "ok " + setBt(arg.equals("1"));
            case "STATE": return "ok " + nfcState();
            case "HOTSPOT": return "ok " + (arg.startsWith("1") ? startHotspot(arg.endsWith(" 5")) : setHotspot(false));
            case "HOTINFO": return "ok " + hotInfo();
            case "WIFINAME": return "ok " + wifiName();
            case "WATCH": {
                String[] a = arg.split(" ");
                try { watchPid = Integer.parseInt(a[0]); } catch (Exception e) { return "err"; }
                return "ok";
            }
            case "UNWATCH": watchPid = 0; return "ok";
            case "A11Y": return "ok " + enableA11y(arg);
            case "PERMS": return "ok " + grantPerms();
            case "KEEP": return "ok " + setKeep(arg.equals("1"));
            case "LOG": return "ok " + recentLog();
            case "PROPS": return "ok " + skinProps();
            case "SHUTDOWN": stop = true; return "ok";
            default: return "err unknown";
        }
    }

    // ------------------------------------------------------------------ watchers

    private void startWatchers() {
        Thread w = new Thread(() -> {
            while (!stop) {
                sleep(400);
                int pid = watchPid;
                if (pid > 0 && !new File("/proc/" + pid).exists()) {
                    watchPid = 0;
                    // An update kills the app too: its old APK goes away within a few seconds. Then
                    // NFC still goes off (nobody owns it any more) but quietly, without the pill.
                    boolean updating = false;
                    for (int i = 0; i < 10 && !updating; i++) { sleep(300); updating = !new File(apk).exists(); }
                    log("AstraDrop gone" + (updating ? " (update)" : "") + ", NFC off");
                    setNfc(false);
                    if (hotOwned) { log("hotspot off"); setHotspot(false); }
                    if (btOwned) { log("bt off"); setBt(false); }
                }
                // a 5 GHz start is over (by us, quick settings or anything else): the user's band back
                Object saved = savedAp;
                if (saved != null) {
                    int st = apState();
                    if (st != AP_ENABLED && st != AP_ENABLING) { savedAp = null; restoreBand(saved); }
                }
            }
        }, "watch");
        w.setDaemon(true);
        w.start();
        // AstraDrop updated (its APK path changes) or uninstalled: start the new engine, or just end
        Thread u = new Thread(() -> {
            while (!stop) {
                sleep(5000);
                if (new File(apk).exists()) continue;
                sleep(1500);   // let the install finish
                String now = execOut("pm", "path", PKG).trim();
                if (now.startsWith("package:")) {
                    String path = now.split("\n")[0].substring(8).trim();
                    log("updated, restarting from " + path);
                    exec("sh", "-c", "CLASSPATH='" + path + "' setsid app_process /system/bin --nice-name=" + NAME
                        + " " + AstraDaemon.class.getName() + " " + secret + " '" + path + "' </dev/null >/dev/null 2>&1 &");
                } else {
                    log("uninstalled, exiting");
                }
                // the new engine asks us to SHUTDOWN; exit anyway if it doesn't
                sleep(8000);
                System.exit(0);
            }
        }, "apk");
        u.setDaemon(true);
        u.start();
        Thread k = new Thread(this::keepWatch, "keep");
        k.setDaemon(true);
        k.start();
    }

    /** Leftovers of an older AstraDrop engine (only ours, by name; never anything else). */
    private static void killStale() {
        int me = android.os.Process.myPid();
        File[] procs = new File("/proc").listFiles();
        if (procs == null) return;
        for (File f : procs) {
            int pid;
            try { pid = Integer.parseInt(f.getName()); } catch (NumberFormatException e) { continue; }
            if (pid == me) continue;
            String cmd = readFile(new File(f, "cmdline"));
            if (cmd.startsWith(NAME + "\0") || cmd.equals(NAME)) {
                android.os.Process.killProcess(pid);
                log("killed stale engine " + pid);
            }
        }
    }

    // ------------------------------------------------------------------ NFC

    /** "switched", "same" or "failed". */
    private synchronized String setNfc(boolean on) {
        String want = on ? "on" : "off";
        if (settled(3000).equals(want)) return "same";
        // vivo's own Settings switch first (keeps its UI in sync), then the standard one
        if (!execOut("getprop", "ro.vivo.os.version").trim().isEmpty()) {
            for (int i = 0; i < 2; i++) {
                String out = execOut("cmd", "app_function", "execute-app-function", "--package", "com.android.settings",
                    "--function", "setDeviceStateItem", "--parameters",
                    "{\"setDeviceStateItemParams\":{\"key\":\"vivo_nfc_settings_screen/nfc_toggle\",\"value\":\"" + on
                        + "\",\"requestInitiatedWhileUnlocked\":true}}");
                if (!isAppFunctionSuccess(out)) break;
                if (settled(5000).equals(want)) return "switched";
            }
        }
        exec("svc", "nfc", on ? "enable" : "disable");
        return settled(5000).equals(want) ? "switched" : "failed";
    }

    private static String nfcState() { return parseNfcState(execOut("dumpsys", "nfc")); }

    private static String settled(long ms) {
        long end = System.currentTimeMillis() + ms;
        String s = nfcState();
        while (!s.equals("on") && !s.equals("off") && System.currentTimeMillis() < end) {
            sleep(150);
            s = nfcState();
        }
        return s;
    }

    /** The normalized state from `dumpsys nfc` (`on`, `off`, `turning on`, `turning off`, or raw/""). */
    public static String parseNfcState(String dump) {
        if (dump == null) return "";
        for (String line : dump.split("\n")) {
            String raw = null;
            int i = line.indexOf("mState=");
            if (i >= 0) {
                raw = line.substring(i + 7).trim();
            } else {
                int j = line.indexOf("State:");
                if (j >= 0) raw = line.substring(j + 6).trim();
            }
            if (raw != null && !raw.isEmpty()) {
                String norm = raw.toLowerCase(java.util.Locale.US).replace('_', ' ').trim();
                switch (norm) {
                    case "on":
                    case "state on":
                    case "3":
                        return "on";
                    case "off":
                    case "state off":
                    case "1":
                        return "off";
                    case "turning on":
                    case "state turning on":
                    case "2":
                        return "turning on";
                    case "turning off":
                    case "state turning off":
                    case "4":
                        return "turning off";
                    default:
                        return norm;
                }
            }
        }
        return "";
    }

    /** True when `cmd app_function` output reports `"isSuccessful": [true]`. */
    public static boolean isAppFunctionSuccess(String out) {
        return out != null && out.replaceAll("\\s+", "").contains("\"isSuccessful\":[true]");
    }

    /** Writes a secure setting the way the settings provider always accepts (vivo ignores "settings put" for some keys). */
    private static void putSecure(String key, String value) {
        exec("content", "insert", "--uri", "content://settings/secure",
            "--bind", "name:s:" + key, "--bind", "value:s:" + value.replace(":", "\\:"));
    }

    private String setKeep(boolean on) {
        keep = on;
        File f = new File(KEEP_FILE);
        try { if (on) f.createNewFile(); else f.delete(); } catch (Exception ignored) {}
        if (on) {
            // what stops a background app on its own: Doze, background restrictions, the standby bucket
            exec("dumpsys", "deviceidle", "whitelist", "+" + PKG);
            exec("cmd", "appops", "set", PKG, "RUN_ANY_IN_BACKGROUND", "allow");
            exec("cmd", "appops", "set", PKG, "RUN_IN_BACKGROUND", "allow");
            exec("am", "set-standby-bucket", PKG, "active");
        }
        return on ? "on" : "off";
    }

    /** Something listens on AstraDrop's HTTPS port (the wake listener, or sharing itself). */
    private static boolean wakePortOpen() {
        for (String t : new String[]{"/proc/net/tcp6", "/proc/net/tcp"}) {
            try (BufferedReader r = new BufferedReader(new java.io.FileReader(t))) {
                String l;
                while ((l = r.readLine()) != null) {
                    String[] c = l.trim().split("\\s+");
                    if (c.length > 3 && c[1].endsWith(":223E") && c[3].equals("0A")) return true;
                }
            } catch (Exception ignored) {}
        }
        return false;
    }

    /**
     * vivo kills AstraDrop when it's swiped from recents; Android then marks its accessibility service
     * "crashed" and never binds it again, so the wake listener is gone. Taking the service out of the
     * enabled list and putting it back (as SolCube's engine does) clears that and starts AstraDrop again,
     * with no notification. Only while the user has it enabled; never adds it on its own.
     */
    private void keepWatch() {
        int down = 0, tick = 0;
        long next = 0, gap = 15_000;
        while (!stop) {
            sleep(5000);
            if (!keep) { down = 0; sleep(25_000); continue; }   // off: barely look
            if (!new File(apk).exists()) { down = 0; continue; }
            if (wakePortOpen()) {
                down = 0;
                // open, but maybe only through the fallback service (with its notification) because the
                // accessibility service is marked crashed: worth a look now and then
                if (++tick % 24 != 0 || !a11yCrashed()) { gap = 15_000; continue; }
                if (System.currentTimeMillis() < next) continue;
            } else {
                if (++down < 2 || System.currentTimeMillis() < next) continue;
                // AstraDrop is running but its listener isn't (no certificate yet, port taken): leave it be
                if (appAlive() && !a11yCrashed()) { down = 0; next = System.currentTimeMillis() + 60_000; continue; }
            }
            String cur = execOut("settings", "get", "secure", "enabled_accessibility_services").trim();
            if (cur.equals("null")) cur = "";
            StringBuilder rest = new StringBuilder();
            boolean listed = false;
            for (String s : cur.split(":")) {
                if (s.isEmpty()) continue;
                if (s.equalsIgnoreCase(A11Y) || s.equalsIgnoreCase(PKG + "/.AstraDropA11y")) { listed = true; continue; }
                if (rest.length() > 0) rest.append(':');
                rest.append(s);
            }
            if (!listed) { next = System.currentTimeMillis() + 60_000; continue; }
            log("wake listener gone, rebinding accessibility service");
            putSecure("enabled_accessibility_services", rest.toString());
            sleep(500);
            putSecure("enabled_accessibility_services", rest.length() == 0 ? A11Y : rest + ":" + A11Y);
            next = System.currentTimeMillis() + gap;
            gap = Math.min(gap * 2, 10 * 60_000);   // AstraDrop not coming up: back off
            down = 0;
        }
    }

    /** A process of AstraDrop's runs (its main one, by name in /proc). */
    private static boolean appAlive() {
        File[] procs = new File("/proc").listFiles();
        if (procs == null) return true;
        for (File f : procs) {
            String n = f.getName();
            if (n.isEmpty() || !Character.isDigit(n.charAt(0))) continue;
            String cmd = readFile(new File(f, "cmdline"));
            int z = cmd.indexOf('\0');
            if ((z >= 0 ? cmd.substring(0, z) : cmd).trim().equals(PKG)) return true;
        }
        return false;
    }

    /** Android gave up on AstraDrop's accessibility service ("Crashed services" in its dump). */
    private static boolean a11yCrashed() {
        for (String l : execOut("dumpsys", "accessibility").split("\n")) {
            if (l.contains("Crashed services") && l.contains(PKG + "/")) return true;
        }
        return false;
    }

    /** Enables AstraDrop's accessibility service without disturbing existing services. */
    private static String enableA11y(String comp) {
        if (comp == null || !comp.startsWith(PKG + "/") || comp.contains(":") || comp.contains("\n")) return "err";
        String cur = execOut("settings", "get", "secure", "enabled_accessibility_services").trim();
        if (cur.equals("null")) cur = "";
        String shortComp = PKG + "/." + comp.substring(comp.lastIndexOf('.') + 1);
        String wrapped = ":" + cur + ":";
        if (!wrapped.contains(":" + comp + ":") && !wrapped.contains(":" + shortComp + ":")) {
            putSecure("enabled_accessibility_services", cur.isEmpty() ? comp : cur + ":" + comp);
            putSecure("accessibility_enabled", "1");
            return "enabled";
        }
        if (!execOut("settings", "get", "secure", "accessibility_enabled").trim().equals("1")) {
            putSecure("accessibility_enabled", "1");
            return "enabled";
        }
        return "same";
    }

    /**
     * Autopilot's "Auto permissions": the runtime permissions AstraDrop would otherwise ask for, and
     * nothing that stops it in the background (Doze allow-list, active standby bucket, background
     * app-ops). Only AstraDrop's own package; never revoked. Returns how many steps worked, "n/total".
     */
    private static String grantPerms() {
        String[][] steps = {
            {"pm", "grant", PKG, "android.permission.POST_NOTIFICATIONS"},
            {"pm", "grant", PKG, "android.permission.NEARBY_WIFI_DEVICES"},
            {"pm", "grant", PKG, "android.permission.BLUETOOTH_ADVERTISE"},
            {"pm", "grant", PKG, "android.permission.BLUETOOTH_SCAN"},
            {"pm", "grant", PKG, "android.permission.BLUETOOTH_CONNECT"},
            {"cmd", "deviceidle", "whitelist", "+" + PKG},
            {"am", "set-standby-bucket", PKG, "active"},
            {"cmd", "appops", "set", PKG, "RUN_IN_BACKGROUND", "allow"},
            {"cmd", "appops", "set", PKG, "RUN_ANY_IN_BACKGROUND", "allow"},
        };
        // MIUI/HyperOS: its own "Autostart" switch is app-op 10008 (OP_AUTO_START); without it the
        // boot job never runs. Untested on real Xiaomi builds: the result goes to the log either way.
        boolean miui = !execOut("getprop", "ro.miui.ui.version.name").trim().isEmpty()
            || !execOut("getprop", "ro.mi.os.version.name").trim().isEmpty();
        if (miui) {
            String[][] more = java.util.Arrays.copyOf(steps, steps.length + 1);
            more[steps.length] = new String[] {"cmd", "appops", "set", PKG, "10008", "allow"};
            steps = more;
        }
        int ok = 0;
        for (String[] c : steps) {
            String out = execOut(c).toLowerCase(java.util.Locale.US);
            if (!out.contains("exception") && !out.contains("error") && !out.contains("unknown")) ok++;
            else log(String.join(" ", c) + ": " + out.trim());
        }
        return ok + "/" + steps.length;
    }

    /** Toggles Bluetooth via shell `svc` and tracks ownership when we turned it on. */
    private String setBt(boolean on) {
        if (on) {
            if (!isGlobalSettingOn("bluetooth_on")) btOwned = true;
            return setRadio("bluetooth", true);
        }
        btOwned = false;
        return setRadio("bluetooth", false);
    }

    private static boolean isGlobalSettingOn(String key) {
        try {
            Process p = new ProcessBuilder("settings", "get", "global", key).start();
            try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream()))) {
                String line = r.readLine();
                if (p.waitFor() != 0) return true;
                String v = line == null ? "" : line.trim();
                return !v.isEmpty() && !"0".equals(v) && !"null".equals(v);
            }
        } catch (Throwable ignored) {
            return true;
        }
    }

    /** Toggles Wi-Fi or Bluetooth via shell `svc`. */
    private static String setRadio(String service, boolean on) {
        exec("svc", service, on ? "enable" : "disable");
        return "switched";
    }

    /** base64 of the connected Wi-Fi's name ("" when not connected). Apps need location access for it; the shell doesn't. */
    private static String wifiName() {
        return java.util.Base64.getEncoder().encodeToString(parseWifiName(execOut("cmd", "wifi", "status")).getBytes(StandardCharsets.UTF_8));
    }

    /** From `cmd wifi status`: the name in `Wifi is connected to "Name"` or `SSID: "Name"`, or "". */
    public static String parseWifiName(String status) {
        if (status == null) return "";
        for (String line : status.split("\n")) {
            String l = line.trim();
            if (l.startsWith("Wifi is connected to \"") && l.endsWith("\"")) {
                return l.substring(22, l.length() - 1);
            }
        }
        for (String line : status.split("\n")) {
            int idx = line.indexOf("SSID: \"");
            if (idx >= 0) {
                int start = idx + 7;
                int end = line.indexOf('"', start);
                if (end > start) {
                    String s = line.substring(start, end);
                    if (!s.equalsIgnoreCase("<unknown ssid>")) return s;
                }
            }
        }
        return "";
    }

    // ------------------------------------------------------------------ hotspot

    private static final int AP_ENABLED = 13, AP_ENABLING = 12;

    private static Object service(String name, String stub) throws Exception {
        Object b = Class.forName("android.os.ServiceManager").getMethod("getService", String.class).invoke(null, name);
        return Class.forName(stub).getMethod("asInterface", android.os.IBinder.class).invoke(null, b);
    }

    private static java.lang.reflect.Method method(Object o, String name) {
        for (java.lang.reflect.Method m : o.getClass().getMethods()) if (m.getName().equals(name)) return m;
        throw new IllegalStateException("no " + name);
    }

    private static Object invokeMethod(Object o, String name, Object... args) throws Exception {
        for (java.lang.reflect.Method m : o.getClass().getMethods()) {
            if (m.getName().equals(name) && m.getParameterCount() == args.length) {
                return m.invoke(o, args);
            }
        }
        throw new IllegalStateException("no " + name + " with " + args.length + " args");
    }

    private static int apState() {
        try {
            Object wifi = service("wifi", "android.net.wifi.IWifiManager$Stub");
            return (Integer) method(wifi, "getWifiApEnabledState").invoke(wifi);
        } catch (Throwable t) { return -1; }
    }

    /** "on|off sec base64(ssid) base64(pass)" of the user's own hotspot (sec: 0 open, 1 WPA2, 2+ WPA3...). */
    private static String hotInfo() {
        try {
            Object wifi = service("wifi", "android.net.wifi.IWifiManager$Stub");
            Object c = method(wifi, "getSoftApConfiguration").invoke(wifi);
            Object ssid = null;
            try {
                Object wifiSsid = c.getClass().getMethod("getWifiSsid").invoke(c);
                if (wifiSsid != null) {
                    String s = wifiSsid.toString();
                    if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) s = s.substring(1, s.length() - 1);
                    ssid = s;
                }
            } catch (Throwable ignored) {}
            if (ssid == null || String.valueOf(ssid).isEmpty()) {
                ssid = c.getClass().getMethod("getSsid").invoke(c);
            }
            Object pass = c.getClass().getMethod("getPassphrase").invoke(c);
            int sec = (Integer) c.getClass().getMethod("getSecurityType").invoke(c);
            java.util.Base64.Encoder e = java.util.Base64.getEncoder();
            return (apState() == AP_ENABLED ? "on" : "off") + " " + sec + " "
                + e.encodeToString(String.valueOf(ssid == null ? "" : ssid).getBytes(StandardCharsets.UTF_8)) + " "
                + e.encodeToString(String.valueOf(pass == null ? "" : pass).getBytes(StandardCharsets.UTF_8));
        } catch (Throwable t) {
            log("hotinfo: " + t);
            return "err";
        }
    }

    private static int callStartTethering(Object conn, boolean showProvisioningUi, Object listener) throws Exception {
        final Object lock = new Object();
        final int[] res = {-99};
        final android.os.Binder cb = new android.os.Binder() {
            @Override protected boolean onTransact(int code, android.os.Parcel d, android.os.Parcel r, int flags) {
                if (code != android.os.IBinder.FIRST_CALL_TRANSACTION) return false;
                d.enforceInterface("android.net.IIntResultListener");
                synchronized (lock) { res[0] = d.readInt(); lock.notifyAll(); }
                return true;
            }
        };
        Class<?> lc = Class.forName("android.net.IIntResultListener");
        Object proxy = java.lang.reflect.Proxy.newProxyInstance(lc.getClassLoader(), new Class<?>[]{lc},
            (p, m, a) -> m.getName().equals("asBinder") ? cb : null);
        Class<?> rc = Class.forName("android.net.TetheringRequestParcel");
        Object req = rc.getDeclaredConstructor().newInstance();
        rc.getField("tetheringType").setInt(req, 0);   // TETHERING_WIFI
        rc.getField("showProvisioningUi").setBoolean(req, showProvisioningUi);
        // without the global scope the hotspot comes up but never gets an address (tested on
        // Android 16): nothing could reach AstraDrop over it
        try { rc.getField("connectivityScope").setInt(req, 1); } catch (Throwable ignored) {}
        try { rc.getField("packageName").set(req, "com.android.shell"); } catch (Throwable ignored) {}
        try { rc.getField("uid").setInt(req, android.os.Process.myUid()); } catch (Throwable ignored) {}
        try {
            invokeMethod(conn, "startTethering", req, "com.android.shell", null, proxy);
        } catch (IllegalStateException e) {
            invokeMethod(conn, "startTethering", req, "com.android.shell", proxy);
        }
        synchronized (lock) { if (res[0] == -99) lock.wait(5000); }
        return res[0];
    }

    /**
     * Hotspot on. With [only5] the user's hotspot is started on 5 GHz only (left to itself the phone
     * often picks 2.4 GHz at 20 MHz, several times slower), then their own band setting is put back
     * so it only applies to this start. Logs the frequency it came up on.
     */
    private synchronized String startHotspot(boolean only5) {
        Object wifi = null, orig = null;
        if (only5 && apState() != AP_ENABLED) {
            try {
                wifi = service("wifi", "android.net.wifi.IWifiManager$Stub");
                orig = method(wifi, "getSoftApConfiguration").invoke(wifi);
                // on disk first: a reboot or a killed engine mid-share must not leave it on 5 GHz only
                writeBandFile(channelsOf(orig));
                Class<?> bc = Class.forName("android.net.wifi.SoftApConfiguration$Builder");
                Object b = bc.getConstructor(orig.getClass()).newInstance(orig);
                bc.getMethod("setBand", int.class).invoke(b, 2);   // BAND_5GHZ
                Object five = bc.getMethod("build").invoke(b);
                log("5 GHz config: " + setApConfig(wifi, five));
            } catch (Throwable t) { log("5 GHz config failed: " + t); orig = null; new File(BAND_FILE).delete(); }
        }
        String r = setHotspot(true);
        int f = waitFrequency();
        log("hotspot " + r + " at " + f + " MHz");
        // Some Wi-Fi chips put the hotspot on 2.4 GHz whenever the phone is on Wi-Fi, whatever band
        // was asked for. Started with Wi-Fi off it gets 5 GHz, and when Wi-Fi comes back the hotspot
        // follows it to the router's channel (still 5 GHz, still 80 MHz). Only done when needed, so
        // phones that pick 5 GHz by themselves never see Wi-Fi blink. Worst case: 2.4 GHz as before.
        if (only5 && r.equals("switched") && f > 0 && f < 3000 && wifiConnected()) {
            log("on 2.4 GHz with Wi-Fi on: restarting with Wi-Fi off");
            setHotspot(false);
            exec("svc", "wifi", "disable");
            long end = System.currentTimeMillis() + 6000;
            while (System.currentTimeMillis() < end && !execOut("cmd", "wifi", "status").contains("Wifi is disabled")) sleep(150);
            String r2 = setHotspot(true);
            int f2 = waitFrequency();
            exec("svc", "wifi", "enable");
            // the hotspot moves to Wi-Fi's channel; if this phone stops it instead, start it again
            long until = System.currentTimeMillis() + 8000;
            while (System.currentTimeMillis() < until && !wifiConnected()) sleep(250);
            sleep(1500);
            if (apState() != AP_ENABLED && apState() != AP_ENABLING) r2 = setHotspot(true);
            f = waitFrequency();
            r = apState() == AP_ENABLED ? "switched" : r2;
            log("restarted: " + f2 + " MHz with Wi-Fi off, " + f + " MHz with Wi-Fi back");
        }
        // the user's own band comes back when the hotspot goes off (doing it now can restart it)
        if (orig != null) { if (apState() == AP_ENABLED) savedAp = orig; else restoreBand(orig); }
        return r + " " + f;
    }

    private static int waitFrequency() {
        int f = 0;
        for (int i = 0; i < 15 && f == 0; i++) { f = apFrequency(); if (f == 0) sleep(200); }
        return f;
    }

    private static boolean wifiConnected() { return execOut("cmd", "wifi", "status").contains("Wifi is connected"); }

    /** The user's hotspot settings from before a 5 GHz start, put back once it's off. */
    private volatile Object savedAp;

    private void restoreBand(Object cfg) {
        if (cfg == null) return;
        try {
            Object wifi = service("wifi", "android.net.wifi.IWifiManager$Stub");
            log("band restored: " + setApConfig(wifi, cfg));
            new File(BAND_FILE).delete();
        } catch (Throwable t) { log("restore failed: " + t); }
    }

    /** The user's band (channels "band=channel,…") while a 5 GHz start is in effect; survives a reboot. */
    private static final String BAND_FILE = "/data/local/tmp/astradrop_band";

    private static String channelsOf(Object cfg) throws Exception {
        android.util.SparseIntArray a = (android.util.SparseIntArray) cfg.getClass().getMethod("getChannels").invoke(cfg);
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < a.size(); i++) s.append(i > 0 ? "," : "").append(a.keyAt(i)).append('=').append(a.valueAt(i));
        return s.toString();
    }

    private static void writeBandFile(String channels) {
        try { java.nio.file.Files.write(new File(BAND_FILE).toPath(), channels.getBytes("UTF-8")); }
        catch (Throwable t) { log("band file: " + t); }
    }

    /**
     * A 5 GHz start that never got its band put back (reboot, killed engine): put it back now, or
     * once the hotspot that's running goes off. Only the band changes; name and password stay as now.
     */
    private void restorePendingBand() {
        File f = new File(BAND_FILE);
        if (!f.exists()) return;
        try {
            String s = new String(java.nio.file.Files.readAllBytes(f.toPath()), "UTF-8").trim();
            android.util.SparseIntArray a = new android.util.SparseIntArray();
            for (String p : s.split(",")) {
                String[] kv = p.split("=");
                if (kv.length == 2) a.put(Integer.parseInt(kv[0].trim()), Integer.parseInt(kv[1].trim()));
            }
            if (a.size() == 0) { f.delete(); return; }
            Object wifi = service("wifi", "android.net.wifi.IWifiManager$Stub");
            Object cur = method(wifi, "getSoftApConfiguration").invoke(wifi);
            Class<?> bc = Class.forName("android.net.wifi.SoftApConfiguration$Builder");
            Object b = bc.getConstructor(cur.getClass()).newInstance(cur);
            bc.getMethod("setChannels", android.util.SparseIntArray.class).invoke(b, a);
            Object cfg = bc.getMethod("build").invoke(b);
            int st = apState();
            log("pending band " + s + (st == AP_ENABLED || st == AP_ENABLING ? ", after the hotspot goes off" : ""));
            if (st == AP_ENABLED || st == AP_ENABLING) savedAp = cfg; else restoreBand(cfg);
        } catch (Throwable t) { log("pending band failed: " + t); }
    }

    private static Object setApConfig(Object wifi, Object cfg) throws Exception {
        for (java.lang.reflect.Method m : wifi.getClass().getMethods()) {
            if (!m.getName().equals("setSoftApConfiguration")) continue;
            if (m.getParameterCount() == 2) return m.invoke(wifi, cfg, "com.android.shell");
            if (m.getParameterCount() == 1) return m.invoke(wifi, cfg);
        }
        throw new IllegalStateException("no setSoftApConfiguration");
    }

    /** The running hotspot's frequency from dumpsys (0 when off or unknown). */
    private static int apFrequency() {
        String d = execOut("sh", "-c", "dumpsys wifi | grep -m1 mCurrentSoftApInfoMap");
        int i = d.indexOf("frequency=");
        if (i < 0) return 0;
        try { return Integer.parseInt(d.substring(i + 10).trim().split("[,} ]")[0].trim()); } catch (Exception e) { return 0; }
    }

    /** "switched", "same" or "failed why" (why = the tethering service's error code, or the exception). */
    private synchronized String setHotspot(boolean on) {
        int st = apState();
        if (on ? st == AP_ENABLED : (st != AP_ENABLED && st != AP_ENABLING)) {
            if (!on) hotOwned = false;
            return "same";
        }
        try {
            Object conn = service("tethering", "android.net.ITetheringConnector$Stub");
            int result;
            if (on) {
                result = callStartTethering(conn, true, null);
                if (result != 0) result = callStartTethering(conn, false, null);
            } else {
                final Object lock = new Object();
                final int[] res = {-99};
                final android.os.Binder cb = new android.os.Binder() {
                    @Override protected boolean onTransact(int code, android.os.Parcel d, android.os.Parcel r, int flags) {
                        if (code != android.os.IBinder.FIRST_CALL_TRANSACTION) return false;
                        d.enforceInterface("android.net.IIntResultListener");
                        synchronized (lock) { res[0] = d.readInt(); lock.notifyAll(); }
                        return true;
                    }
                };
                Class<?> lc = Class.forName("android.net.IIntResultListener");
                Object listener = java.lang.reflect.Proxy.newProxyInstance(lc.getClassLoader(), new Class<?>[]{lc},
                    (p, m, a) -> m.getName().equals("asBinder") ? cb : null);
                try {
                    invokeMethod(conn, "stopTethering", 0, "com.android.shell", null, listener);
                } catch (IllegalStateException e) {
                    invokeMethod(conn, "stopTethering", 0, "com.android.shell", listener);
                }
                synchronized (lock) { if (res[0] == -99) lock.wait(5000); }
                result = res[0];
            }
            if (result != 0) return "failed " + result;
            long end = System.currentTimeMillis() + 8000;
            while (System.currentTimeMillis() < end && (apState() == AP_ENABLED) != on) sleep(150);
            boolean ok = (apState() == AP_ENABLED) == on;
            if (ok) hotOwned = on;
            return ok ? "switched" : "failed timeout";
        } catch (Throwable t) {
            log("hotspot: " + t);
            return "failed " + t.getClass().getSimpleName();
        }
    }

    // ------------------------------------------------------------------ helpers

    /** Asks an engine already on the port (null if none answers). */
    private static String ask(String secret, String cmd) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", PORT), 300);
            s.setSoTimeout(1500);
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            String nonce = in.readLine();
            if (nonce == null) return null;
            s.getOutputStream().write((cmd + " " + mac(secret, nonce + " " + cmd) + "\n").getBytes(StandardCharsets.UTF_8));
            return in.readLine();
        } catch (Exception e) {
            return null;
        }
    }

    public static String mac(String secret, String msg) {
        try {
            Mac m = Mac.getInstance("HmacSHA256");
            m.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            StringBuilder sb = new StringBuilder();
            for (byte b : m.doFinal(msg.getBytes(StandardCharsets.UTF_8))) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static String nonce() {
        byte[] b = new byte[16];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    private static void exec(String... cmd) { execOut(cmd); }

    private static String execOut(String... cmd) {
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String l;
                while ((l = r.readLine()) != null) sb.append(l).append('\n');
            }
            p.waitFor();
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static String readFile(File f) {
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            byte[] b = new byte[256];
            int n = in.read(b);
            return n > 0 ? new String(b, 0, n, StandardCharsets.UTF_8) : "";
        } catch (Exception e) {
            return "";
        }
    }

    private static void sleep(long ms) { try { Thread.sleep(ms); } catch (InterruptedException ignored) {} }

    /** The last lines it logged, for AstraDrop's "Copy diagnostics" (apps can't read others' logcat). */
    private static final java.util.ArrayDeque<String> recent = new java.util.ArrayDeque<>();

    private static void log(String m) {
        exec("log", "-t", TAG, m);
        String line = new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(new java.util.Date()) + " " + m.replace('\n', ' ');
        synchronized (recent) { recent.addLast(line); while (recent.size() > 40) recent.removeFirst(); }
    }

    /**
     * The phone's own skin, version and region properties (names differ per brand and aren't
     * documented), for diagnostics. No serial numbers or IDs: only keys matching these words.
     */
    private static String skinProps() {
        java.util.regex.Pattern want = java.util.regex.Pattern.compile(
            "\\[(ro\\.(build\\.version\\.(?!sdk|security|incremental|base_os|preview|codename|all_codenames|min_supported|known_codenames)[a-z_.]+|[a-z]+\\.(os|rom|ui|ux)[a-z_.]*version[a-z_.]*|[a-z_.]*region[a-z_.]*|product\\.mod_device|csc\\.sales_code|vivo\\.product\\.overseas))\\]: \\[(.*)\\]");
        StringBuilder s = new StringBuilder();
        int n = 0;
        for (String line : execOut("getprop").split("\n")) {
            java.util.regex.Matcher m = want.matcher(line.trim());
            if (!m.matches() || m.group(m.groupCount()).isEmpty() || n++ >= 40) continue;
            if (s.length() > 0) s.append('\u001e');
            s.append(m.group(1)).append('=').append(m.group(m.groupCount()));
        }
        return s.toString();
    }

    /** One line: entries separated by U+001E. */
    private static String recentLog() { synchronized (recent) { return String.join("\u001e", recent); } }
}
