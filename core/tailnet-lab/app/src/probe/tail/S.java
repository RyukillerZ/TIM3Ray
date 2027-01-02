package probe.tail;

import android.app.*;
import android.content.Intent;
import android.net.*;
import android.os.ParcelFileDescriptor;
import java.io.*;

/** Starts the node as the app itself would, from a foreground service. No wake lock, no battery exemption. */
public class S extends VpnService {
  private Process node; private Intent last;
  @Override public void onDestroy() { if (node != null) node.destroy(); super.onDestroy(); }
  /** Another VPN (TIM3Ray's) took the slot: go on without it, through that VPN's local proxy. */
  @Override public void onRevoke() {
    android.util.Log.i("TAILPROBE", "links: the VPN slot was taken"); if (node != null) node.destroy();
    last.removeExtra("addr"); last.putExtra("proxy", "http://127.0.0.1:10808"); new android.os.Handler(getMainLooper()).postDelayed(() -> onStartCommand(last, 0, 0), 4000);
  }
  @Override public int onStartCommand(Intent i, int f, int id) {
    getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel("c", "c", NotificationManager.IMPORTANCE_LOW));
    startForeground(1, new Notification.Builder(this, "c").setSmallIcon(android.R.drawable.ic_menu_compass).build());
    last = i; if (node != null) node.destroy();
    try {
      StringBuilder links = new StringBuilder();
      ConnectivityManager cm = getSystemService(ConnectivityManager.class);
      LinkProperties lp = cm.getLinkProperties(cm.getActiveNetwork());
      for (LinkAddress a : lp.getLinkAddresses()) if (a.getAddress() instanceof java.net.Inet4Address) links.append(lp.getInterfaceName()).append('=').append(a).append(' ');
      ProcessBuilder b = new ProcessBuilder(getApplicationInfo().nativeLibraryDir + "/libtailprobe.so", getFilesDir() + "/ts", i.getStringExtra("control"), i.getStringExtra("key"));
      b.environment().put("LINKS", links.toString()); b.environment().put("HOME", getFilesDir().getPath()); b.environment().put("TMPDIR", getCacheDir().getPath());
      b.environment().put("SSL_CERT_DIR", "/apex/com.android.conscrypt/cacerts:/system/etc/security/cacerts");
      String ca = i.getStringExtra("ca"); // the test server's own certificate, next to the phone's
      if (ca != null) { File d = new File(getFilesDir(), "ca"); d.mkdirs(); try (FileOutputStream o = new FileOutputStream(new File(d, "lab.pem"))) { o.write(android.util.Base64.decode(ca, 0)); } b.environment().put("SSL_CERT_DIR", d + ":" + b.environment().get("SSL_CERT_DIR")); }
      String addr = i.getStringExtra("addr");
      if (addr != null) {
        ParcelFileDescriptor t = new Builder().setSession("tail").setMtu(1280).addAddress(addr, 32).addRoute("100.64.0.0", 10).addDisallowedApplication(getPackageName()).establish();
        LocalServerSocket door = new LocalServerSocket("probe.tun"); b.environment().put("TUN", "probe.tun");
        new Thread(() -> { try { LocalSocket c = door.accept(); c.setFileDescriptorsForSend(new FileDescriptor[] {t.getFileDescriptor()}); c.getOutputStream().write(1); c.getOutputStream().flush(); Thread.sleep(500); c.close(); door.close(); t.close(); } catch (Exception e) { android.util.Log.i("TAILPROBE", "links: tun " + e); } }).start();
      }
      b.redirectErrorStream(true); String px = i.getStringExtra("proxy"); if (px != null) { b.environment().put("HTTP_PROXY", px); b.environment().put("HTTPS_PROXY", px); } b.environment().put("TS_NO_LOGS_NO_SUPPORT", "true"); Process p = node = b.start(); android.util.Log.i("TAILPROBE", "links " + links);
      String control = i.getStringExtra("control");
      new Thread(() -> { for (String u : new String[] {control + "/health", "https://controlplane.tailscale.com/derpmap/default"}) try { android.util.Log.i("TAILPROBE", "links: the app itself reads " + u + " " + ((java.net.HttpURLConnection) new java.net.URL(u).openConnection()).getResponseCode()); } catch (Exception e) { android.util.Log.i("TAILPROBE", "links: " + u + " " + e); } }).start();
      new Thread(() -> { try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) { String l; while ((l = r.readLine()) != null) android.util.Log.i("TAILPROBE", l); android.util.Log.i("TAILPROBE", "ended " + p.waitFor()); } catch (Exception e) { android.util.Log.i("TAILPROBE", "" + e); } }).start();
    } catch (Exception e) { android.util.Log.i("TAILPROBE", "FAILED " + e); }
    return START_NOT_STICKY;
  }
}
