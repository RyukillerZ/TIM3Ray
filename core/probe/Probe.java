import android.content.Context;
import android.provider.Settings;
import java.lang.reflect.Field;

/** Reads or writes a global setting as an ordinary app would: run under the app's uid with its package name. */
public class Probe {
    public static void main(String[] a) throws Exception {
        android.os.Looper.prepareMainLooper();
        Class<?> at = Class.forName("android.app.ActivityThread");
        Object main = at.getMethod("systemMain").invoke(null);
        Context sys = (Context) at.getMethod("getSystemContext").invoke(main);
        Context c = sys.createPackageContext(a[0], 0);
        Field f = c.getClass().getDeclaredField("mAttributionSource"); f.setAccessible(true);
        Object s = f.get(c);
        f.set(c, s.getClass().getMethod("withPackageName", String.class).invoke(s, a[0]));
        try {
            if (a.length > 2) System.out.println("put " + a[1] + "=" + a[2] + ": " + Settings.Global.putInt(c.getContentResolver(), a[1], Integer.parseInt(a[2])));
            System.out.println("get " + a[1] + " = " + Settings.Global.getString(c.getContentResolver(), a[1]));
        } catch (Throwable t) { System.out.println(a[1] + " -> " + t); }
        System.exit(0);
    }
}
