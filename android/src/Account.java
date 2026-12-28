package app.duewell.ledger;

import android.app.*;
import android.content.*;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.*;

abstract class Account extends Ui {
    static final int MAX_RESPONSE_BYTES = 1048576;
    boolean demo;
    JSONObject profile;
    Store db;
    String bearer="", poll="";
    final ExecutorService worker=Executors.newSingleThreadExecutor();
    interface Ready { void done(JSONObject result); }
    interface Failed { void onError(String message); }
    abstract void render();
    abstract void landing();

    void restore() {
        demo=prefs.getBoolean("demo",false);
        bearer=CryptoBox.getSecretPref(this,prefs,"session","");
        poll=CryptoBox.getSecretPref(this,prefs,"oauth-poll","");
        try { profile=new JSONObject(CryptoBox.getSecretPref(this,prefs,"profile","{}")); }
        catch(Exception ignored) { profile=new JSONObject(); }
        if(demo || (!profile.optString("sub").isEmpty() && !bearer.isEmpty())) {
            openStore();render();
        } else landing();
    }
    void openStore() {
        if(db!=null) db.close();
        db=new Store(this,demo?"demo":fingerprint(profile.optString("sub")));
    }
    static String fingerprint(String s) {
        try {
            byte[] hash=MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder id=new StringBuilder();
            for(byte b:hash) id.append(String.format(java.util.Locale.ROOT,"%02x",b&255));
            return id.toString();
        } catch(Exception e) { throw new IllegalStateException(e); }
    }
    void startDemo() {
        demo=true;prefs.edit().putBoolean("demo",true).apply();
        openStore();
        ReminderScheduler.schedule(this, prefs.getBoolean("demo:auto_digest", false));
        render();
    }
    void leaveDemo() {
        QrShare.pruneCache(this);
        demo=false;prefs.edit().putBoolean("demo",false).apply();
        tab="Dashboard";restore();
    }
    void update(JSONObject v) {
        profile=v;
        CryptoBox.putSecretPref(this,prefs,"profile",v.toString());
    }
    JSONObject object(String key,String value) {
        JSONObject o=new JSONObject();
        try { o.put(key,value); } catch(JSONException e) { throw new IllegalArgumentException(e); }
        return o;
    }
    HttpURLConnection connection(String path,String session) throws Exception {
        if(Config.URL.isEmpty()) throw new IOException("Local-only build. Connect a Render/HTTPS server for cloud sign-in.");
        if(!Config.URL.startsWith("https://")) throw new IOException("Server URL must use HTTPS.");
        HttpURLConnection c=(HttpURLConnection)new URL(Config.URL+path).openConnection();
        c.setConnectTimeout(8000);c.setReadTimeout(10000);c.setInstanceFollowRedirects(false);
        if(!session.isEmpty()) c.setRequestProperty("Authorization","Bearer "+session);
        return c;
    }
    private static byte[] readBounded(InputStream stream,int maxBytes) throws IOException {
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        byte[] buffer=new byte[4096];int n;
        while((n=stream.read(buffer))!=-1) {
            if(bytes.size()+n>maxBytes) throw new IOException("Server response was too large.");
            bytes.write(buffer,0,n);
        }
        return bytes.toByteArray();
    }
    JSONObject request(String path,JSONObject data,String session) throws Exception {
        HttpURLConnection c=connection(path,session);
        try {
            if(data!=null) {
                c.setRequestMethod("POST");c.setDoOutput(true);c.setRequestProperty("Content-Type","application/json");
                try(OutputStream out=c.getOutputStream()) { out.write(data.toString().getBytes(StandardCharsets.UTF_8)); }
            }
            int status=c.getResponseCode();
            try(InputStream stream=status<300?c.getInputStream():c.getErrorStream()) {
                if(stream==null) throw new IOException("Server returned HTTP "+status);
                byte[] raw=readBounded(stream,MAX_RESPONSE_BYTES);
                JSONObject o=new JSONObject(new String(raw,StandardCharsets.UTF_8));
                if(status>=300) throw new IOException(o.optString("error","Service unavailable."));
                return o;
            }
        } finally { c.disconnect(); }
    }
    void runBg(Runnable task) {
        if(!worker.isShutdown()) {
            try { worker.execute(task); } catch(RejectedExecutionException ignored) {}
        }
    }
    void api(String path,JSONObject body,Ready callback) {
        api(path,body,callback,this::note);
    }
    void api(String path,JSONObject body,Ready callback,Failed onError) {
        String session=bearer;
        runBg(()->{
            try {
                JSONObject data=request(path,body,session);
                runOnUiThread(()->{ if(!isFinishing() && !isDestroyed() && session.equals(bearer)) callback.done(data); });
            } catch(Exception e) {
                String msg=e instanceof IOException && !(e instanceof java.net.SocketException) && !(e instanceof java.net.SocketTimeoutException)?e.getMessage():"Can’t reach Duewell. Try again.";
                runOnUiThread(()->{ if(!isFinishing() && !isDestroyed()) onError.onError(msg); });
            }
        });
    }
    void beginLogin() {
        api("/auth/start",new JSONObject(),v->{
            Uri parsed=Uri.parse(v.optString("url",""));
            if(!"https".equalsIgnoreCase(parsed.getScheme()) || !"accounts.google.com".equalsIgnoreCase(parsed.getHost())) {
                note("Invalid sign-in address returned by server.");
                return;
            }
            poll=v.optString("poll");
            CryptoBox.putSecretPref(this,prefs,"oauth-poll",poll);
            Intent intent=new Intent(Intent.ACTION_VIEW,parsed);
            try { startActivity(intent); } catch(ActivityNotFoundException e) { note("Install a browser to continue."); }
            if(db==null) landing();else render();
        });
    }
    void finishLogin() {
        api("/auth/finish",object("poll",poll),v->{
            if(v.optBoolean("waiting")) { note("Complete Google sign-in in your browser first."); return; }
            JSONObject next=v.optJSONObject("profile");
            if(next==null || next.optString("sub").isEmpty() || v.optString("token").isEmpty()) return;
            bearer=v.optString("token");poll="";
            CryptoBox.putSecretPref(this,prefs,"session",bearer);
            CryptoBox.putSecretPref(this,prefs,"oauth-poll","");
            update(next);openStore();tab="Dashboard";render();
        });
    }
    void grant(Runnable proceed) {
        if(demo) { proceed.run(); return; }
        api("/me",null,v->{
            update(v);
            if(v.optBoolean("active")) proceed.run();
            else { note("An active subscription is required.");tab="Settings";render(); }
        });
    }
    void signOut() {
        QrShare.pruneCache(this);
        if(!bearer.isEmpty()) {
            String prior=bearer;
            runBg(()->{try { request("/logout",new JSONObject(),prior); } catch(Exception ignored) {}});
        }
        CryptoBox.putSecretPref(this,prefs,"session","");
        CryptoBox.putSecretPref(this,prefs,"profile","");
        CryptoBox.putSecretPref(this,prefs,"oauth-poll","");
        bearer="";poll="";profile=new JSONObject();
        if(db!=null) {db.close();db=null;}
        tab="Dashboard";landing();
    }
    void showQr(LinearLayout target) {
        String session=bearer;
        runBg(()->{
            try {
                HttpURLConnection c=connection("/qr",session);
                Bitmap image;
                try {
                    int status=c.getResponseCode();
                    if(status!=200) throw new IOException("QR unavailable (HTTP "+status+")");
                    try(InputStream in=c.getInputStream()) {
                        byte[] raw=readBounded(in,MAX_RESPONSE_BYTES);
                        image=BitmapFactory.decodeByteArray(raw,0,raw.length);
                    }
                } finally {c.disconnect();}
                if(image==null) throw new IOException("Unreadable QR");
                runOnUiThread(()->{
                    if(!target.isAttachedToWindow() || !session.equals(bearer)) return;
                    ImageView view=new ImageView(this);
                    view.setImageBitmap(image);view.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    view.setBackgroundColor(0xffffffff);view.setContentDescription("Owner’s UPI payment QR");
                    target.addView(view,new LinearLayout.LayoutParams(-1,dp(210)));
                });
            } catch(Exception ex) { runOnUiThread(()->note("Could not open the payment QR.")); }
        });
    }
    @Override public void onDestroy() {
        QrShare.pruneCache(this);
        worker.shutdownNow();
        if(db!=null) db.close();
        super.onDestroy();
    }
}
