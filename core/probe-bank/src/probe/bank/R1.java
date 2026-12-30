package probe.bank;
import android.content.*; import android.provider.Settings; import android.util.Log;
import java.io.*; import java.net.*; import java.nio.*;
/** An ordinary app that holds WRITE_SECURE_SETTINGS: writes a debugging switch, or says hello to adbd over loopback. */
public class R1 extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        PendingResult r = goAsync(); String tag = i.getStringExtra("tag");
        new Thread(() -> { String out;
            try { out = i.hasExtra("port") ? hello(i.getIntExtra("port", 0)) : write(c, i.getStringExtra("key"), i.getIntExtra("value", 0)); }
            catch (Throwable t) { out = t.toString(); }
            Log.i("BANKPROBE", "[" + tag + "] " + out); r.finish(); }).start();
    }
    static String write(Context c, String k, int v) {
        boolean ok = Settings.Global.putInt(c.getContentResolver(), k, v);
        return "app wrote " + k + "=" + v + " accepted=" + ok + " reads " + Settings.Global.getInt(c.getContentResolver(), k, -1);
    }
    static String hello(int port) throws IOException {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port), 3000); s.setSoTimeout(4000);
            byte[] id = "host::\0".getBytes(); int sum = 0; for (byte b : id) sum += b & 255; int cmd = 0x4e584e43;
            ByteBuffer b = ByteBuffer.allocate(24 + id.length).order(ByteOrder.LITTLE_ENDIAN);
            b.putInt(cmd).putInt(0x01000001).putInt(262144).putInt(id.length).putInt(sum).putInt(~cmd).put(id);
            s.getOutputStream().write(b.array()); byte[] a = new byte[4]; new DataInputStream(s.getInputStream()).readFully(a);
            return "loopback " + port + ": adbd answers " + new String(a);
        }
    }
}
