import android.content.Context;
import java.lang.reflect.*;

/** As the shell user: may the hotspot helper read and change Android's own "turn off hotspot automatically"? */
public class Probe {
    static Object call(Object o, String n, Class<?>[] t, Object... a) throws Exception { return o.getClass().getMethod(n, t).invoke(o, a); }
    static Object with(Object cfg, boolean on, long ms) throws Exception {
        Class<?> b = Class.forName("android.net.wifi.SoftApConfiguration$Builder"); Object x = b.getConstructor(cfg.getClass()).newInstance(cfg);
        b.getMethod("setAutoShutdownEnabled", boolean.class).invoke(x, on);
        if (ms >= 0) b.getMethod("setShutdownTimeoutMillis", long.class).invoke(x, ms);
        return b.getMethod("build").invoke(x);
    }
    public static void main(String[] args) throws Exception {
        android.os.Looper.prepareMainLooper();
        Class<?> at = Class.forName("android.app.ActivityThread"); Object main = at.getMethod("systemMain").invoke(null);
        Context c = ((Context) at.getMethod("getSystemContext").invoke(main)).createPackageContext("com.android.shell", 0);
        if (android.os.Build.VERSION.SDK_INT < 31) { Field f = c.getClass().getDeclaredField("mOpPackageName"); f.setAccessible(true); f.set(c, "com.android.shell"); }
        else { Field f = c.getClass().getDeclaredField("mAttributionSource"); f.setAccessible(true); Object s = f.get(c); f.set(c, s.getClass().getMethod("withPackageName", String.class).invoke(s, "com.android.shell")); }
        Object w = c.getSystemService("wifi"); Object cfg = call(w, "getSoftApConfiguration", new Class[0]);
        Class<?> t = Class.forName("android.net.wifi.SoftApConfiguration");
        System.out.println("uid " + android.os.Process.myUid() + " auto=" + call(cfg, "isAutoShutdownEnabled", new Class[0]) + " ms=" + call(cfg, "getShutdownTimeoutMillis", new Class[0]));
        switch (args[0]) {
            case "set":
                Object ok = call(w, "setSoftApConfiguration", new Class[]{t}, with(cfg, args[1].equals("on"), args.length > 2 ? Long.parseLong(args[2]) : -1));
                Object now = call(w, "getSoftApConfiguration", new Class[0]);
                System.out.println("set " + args[1] + " accepted=" + ok + " -> auto=" + call(now, "isAutoShutdownEnabled", new Class[0]) + " ms=" + call(now, "getShutdownTimeoutMillis", new Class[0])
                    + " same name and password=" + (String.valueOf(call(cfg, "getSsid", new Class[0])).equals(String.valueOf(call(now, "getSsid", new Class[0]))) && String.valueOf(call(cfg, "getPassphrase", new Class[0])).equals(String.valueOf(call(now, "getPassphrase", new Class[0])))));
                break;
            case "start": System.out.println("start accepted=" + call(w, "startTetheredHotspot", new Class[]{t}, (Object) null)); break;
            case "stop": System.out.println("stop=" + call(w, "stopSoftAp", new Class[0])); break;
            case "state": break;
        }
        System.out.println("ap state=" + call(w, "getWifiApState", new Class[0])); // 11 off, 13 on
        System.exit(0);
    }
}
