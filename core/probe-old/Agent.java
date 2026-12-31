import android.content.Context;
import android.net.*;
import android.os.*;

/** Android 10 only: a "mobile data for tethering" network that is ours. */
class Agent extends NetworkAgent {
    Agent(Looper l, Context c, NetworkInfo i, NetworkCapabilities n, LinkProperties p) { super(l, c, "tim3", i, n, p, 40); }
    @Override protected void unwanted() { OldProbe.say("agent: unwanted"); }
    static Object make(Context c, String iface) throws Throwable {
        NetworkCapabilities n = new NetworkCapabilities();
        NetworkCapabilities.class.getMethod("clearAll").invoke(n);
        NetworkCapabilities.class.getMethod("addTransportType", int.class).invoke(n, 0);
        for (int cap : new int[]{2, 13, 14, 15, 18, 20, 21}) NetworkCapabilities.class.getMethod("addCapability", int.class).invoke(n, cap);
        NetworkInfo i = NetworkInfo.class.getConstructor(int.class, int.class, String.class, String.class).newInstance(4, 0, "MOBILE_DUN", "");
        NetworkInfo.class.getMethod("setDetailedState", NetworkInfo.DetailedState.class, String.class, String.class).invoke(i, NetworkInfo.DetailedState.CONNECTED, null, null);
        NetworkInfo.class.getMethod("setIsAvailable", boolean.class).invoke(i, true);
        LinkProperties p = new LinkProperties(); LinkProperties.class.getMethod("setInterfaceName", String.class).invoke(p, iface);
        HandlerThread h = new HandlerThread("agent"); h.start();
        Agent g = new Agent(h.getLooper(), c, i, n, p);
        return "netId " + NetworkAgent.class.getField("netId").getInt(g);
    }
}
