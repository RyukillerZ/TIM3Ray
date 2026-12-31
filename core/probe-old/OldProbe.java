import android.content.Context;
import android.net.*;
import android.os.*;
import java.lang.reflect.*;
import java.net.InetAddress;
import java.util.*;

/** Run by app_process as the shell user: what this Android lets the hotspot helper do. */
public class OldProbe {
    static void say(String s) { System.out.println("P " + s); }
    static Throwable root(Throwable t) { while (t instanceof InvocationTargetException && t.getCause() != null) t = t.getCause(); return t; }
    interface Step { Object run() throws Throwable; }
    static Object step(String what, Step s) {
        try { Object r = s.run(); say("OK   " + what + (r == null ? "" : " -> " + r)); return r == null ? true : r; }
        catch (Throwable t) { say("FAIL " + what + ": " + root(t)); return null; }
    }
    public static void main(String[] a) throws Throwable {
        Looper.prepareMainLooper();
        Class<?> at = Class.forName("android.app.ActivityThread");
        Context sys = (Context) at.getMethod("getSystemContext").invoke(at.getMethod("systemMain").invoke(null));
        final Context c = sys.createPackageContext("com.android.shell", 0);
        for (String f : new String[]{"mOpPackageName", "mAttributionSource"}) try {
            Field x = c.getClass().getDeclaredField(f); x.setAccessible(true); Object v = x.get(c);
            x.set(c, v instanceof String || v == null ? "com.android.shell" : v.getClass().getMethod("withPackageName", String.class).invoke(v, "com.android.shell"));
        } catch (NoSuchFieldException e) { say("no field " + f); }
        say("Android " + Build.VERSION.RELEASE + " api " + Build.VERSION.SDK_INT + " uid " + android.os.Process.myUid() + " op " + c.getClass().getMethod("getOpPackageName").invoke(c));
        final Object tm = c.getSystemService("tethering"), tn = c.getSystemService("test_network");
        say("tethering service: " + tm + ", test network service: " + tn);
        if (tm != null) for (Method m : tm.getClass().getMethods()) if (m.getName().contains("referTest")) say("has " + m);
        final ConnectivityManager cm = (ConnectivityManager) c.getSystemService("connectivity");
        final Network[] own = new Network[1]; final Binder life = new Binder();
        HandlerThread h = new HandlerThread("p"); h.start();
        final Object tun = step("create a TUN", () -> {
            Constructor<LinkAddress> k = LinkAddress.class.getDeclaredConstructor(InetAddress.class, int.class); k.setAccessible(true);
            LinkAddress l = k.newInstance(InetAddress.getByName("192.0.2.2"), 24);
            try { return tn.getClass().getMethod("createTunInterface", Collection.class).invoke(tn, Collections.singletonList(l)); }
            catch (NoSuchMethodException e) { return tn.getClass().getMethod("createTunInterface", LinkAddress[].class).invoke(tn, (Object) new LinkAddress[]{l}); }
        });
        final String[] name = new String[1];
        if (tun != null) step("its name", () -> name[0] = (String) tun.getClass().getMethod("getInterfaceName").invoke(tun));
        step("ask for the test network", () -> { NetworkRequest.Builder b = new NetworkRequest.Builder();
            b.getClass().getMethod("clearCapabilities").invoke(b); b.addTransportType(7);
            cm.requestNetwork(b.build(), new ConnectivityManager.NetworkCallback() { public void onAvailable(Network n) { own[0] = n; } }, new Handler(h.getLooper())); return null; });
        step("make it a network", () -> { LinkProperties p = new LinkProperties();
            LinkProperties.class.getMethod("setInterfaceName", String.class).invoke(p, name[0]);
            LinkProperties.class.getMethod("setDnsServers", Collection.class).invoke(p, Collections.singletonList(InetAddress.getByName("1.1.1.1")));
            tn.getClass().getMethod("setupTestNetwork", LinkProperties.class, boolean.class, IBinder.class).invoke(tn, p, true, life); return null; });
        Thread.sleep(3000); say("test network seen: " + own[0]);
        if (tm != null) step("prefer our network for the hotspot", () -> { tm.getClass().getMethod("setPreferTestNetworks", boolean.class).invoke(tm, true); return null; });
        if (tm != null) step("back to normal", () -> { tm.getClass().getMethod("setPreferTestNetworks", boolean.class).invoke(tm, false); return null; });
        if (Build.VERSION.SDK_INT <= 29) step("Android 10: may the shell register a network of its own?", () -> Agent.make(c, name[0]));
        Thread.sleep(2000);
        for (Network n : cm.getAllNetworks()) say("network " + n + " " + cm.getNetworkCapabilities(n));
        if (a.length > 0) { say("holding"); Thread.sleep(Long.parseLong(a[0]) * 1000); }
        System.exit(0);
    }
}
