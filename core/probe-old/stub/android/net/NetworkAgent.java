package android.net;
/** Compile-time shape of Android 10's own class; never packaged. */
public abstract class NetworkAgent extends android.os.Handler {
    public NetworkAgent(android.os.Looper l, android.content.Context c, String tag, NetworkInfo i, NetworkCapabilities n, LinkProperties p, int score) { super(l); }
    protected abstract void unwanted();
}
