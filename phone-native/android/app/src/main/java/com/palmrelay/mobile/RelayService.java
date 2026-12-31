package com.palmrelay.mobile;

import android.app.*;
import android.content.*;
import android.os.*;
import org.json.*;
import java.net.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;

public class RelayService extends Service {
    static volatile RelayService current;
    static volatile String lastMessage="";
    volatile boolean connected;
    volatile JSONObject task;
    volatile String state = "Connecting";
    volatile boolean running;
    String endpoint, token, session;
    long deadline;
    final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
    final Handler ui = new Handler(Looper.getMainLooper());
    final BroadcastReceiver off = new BroadcastReceiver() {
        public void onReceive(Context c, Intent i) { halt(); }
    };
    public IBinder onBind(Intent i) { return null; }
    public void onCreate() {
        super.onCreate();
        registerReceiver(off,new IntentFilter(Intent.ACTION_SCREEN_OFF));
        NotificationManager nm=getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("relay","Palm Relay session",NotificationManager.IMPORTANCE_LOW));
    }
    Notification notice(String s) {
        PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent stop=PendingIntent.getService(this,1,new Intent(this,RelayService.class).setAction("STOP"),PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this,"relay").setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("Palm Relay").setContentText(s).setContentIntent(open).addAction(android.R.drawable.ic_menu_close_clear_cancel,"Stop",stop).setOngoing(true).setVisibility(Notification.VISIBILITY_PRIVATE).build();
    }
    void update(String s) { state=s; if(running) getSystemService(NotificationManager.class).notify(17,notice(s)); }
    public int onStartCommand(Intent i,int f,int id) {
        if(i==null || "STOP".equals(i.getAction())) { halt(); return START_NOT_STICKY; }
        if(running) return START_NOT_STICKY;
        endpoint=i.getStringExtra("endpoint"); token=i.getStringExtra("token");
        running=true; connected=false; lastMessage=""; current=this; deadline=SystemClock.elapsedRealtime()+1800000;
        startForeground(17,notice("Connecting"));
        worker.scheduleWithFixedDelay(()->{
            if(!running)return;
            if(SystemClock.elapsedRealtime()>=deadline){ui.post(this::halt);return;}
            try {
                if(session==null) session=call("/phone/begin",new JSONObject()).getString("session");
                JSONObject b=credentials();
                JSONObject incoming=call("/phone/poll",b).optJSONObject("task");
                if(!running)return;
                task=incoming; connected=true;
                update(task==null?"Connected — waiting for a request":"Request waiting — tap to review");
            } catch(Exception e) { task=null; lastMessage=connected?"Connection lost. Tap Connect to try again.":"Could not connect. Make sure your pairing code was registered, then try again."; update("Connection lost — reconnect in Palm Relay"); ui.post(this::halt); }
        },0,3,TimeUnit.SECONDS);
        return START_NOT_STICKY;
    }
    JSONObject credentials() throws JSONException { return new JSONObject().put("session",session); }
    JSONObject call(String path,JSONObject body) throws Exception {
        URL u=new URL(endpoint+path);
        if(!"https".equals(u.getProtocol()) || u.getUserInfo()!=null)throw new SecurityException();
        HttpURLConnection c=(HttpURLConnection)u.openConnection();
        try {
            c.setInstanceFollowRedirects(false); c.setConnectTimeout(6000); c.setReadTimeout(6000);
            c.setRequestMethod("POST"); c.setDoOutput(true); c.setRequestProperty("Content-Type","application/json"); c.setRequestProperty("Authorization","Bearer "+token);
            try(OutputStream out=c.getOutputStream()){out.write(body.toString().getBytes(StandardCharsets.UTF_8));}
            if(c.getResponseCode()!=200) throw new IOException("Relay rejected request");
            try(InputStream in=c.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){
                byte[] buf=new byte[1024]; int n;
                while((n=in.read(buf))!=-1){if(out.size()+n>16384)throw new IOException("Response too large");out.write(buf,0,n);}
                return new JSONObject(out.toString("UTF-8"));
            }
        } finally { c.disconnect(); }
    }
    interface Claim { void done(boolean ok); }
    void decide(JSONObject displayed,boolean approve,Claim result) {
        if(!running){result.done(false);return;}
        worker.execute(()->{
            boolean ok=false;
            try {
                if(running && task!=null && task.toString().equals(displayed.toString())) {
                    JSONObject reply=call(approve?"/phone/claim":"/phone/decline",credentials().put("id",displayed.getString("id")));
                    ok=running && reply.getString("state").equals(approve?"claimed":"declined")
                        && reply.getString("id").equals(displayed.getString("id"))
                        && reply.getString("action").equals(displayed.getString("action"))
                        && reply.getString("value").equals(displayed.getString("value"));
                    task=null;
                }
            } catch(Exception ignored){}
            boolean accepted=ok; ui.post(()->result.done(accepted && running));
        });
    }
    void result(String id,boolean launched) {
        if(!running)return;
        worker.execute(()->{try{call("/phone/result",credentials().put("id",id).put("state",launched?"launched":"failed"));}catch(Exception ignored){}});
    }
    void screenResult(String id,String jpeg) {
        if(!running)return;
        worker.execute(()->{try{call("/phone/screen_result",credentials().put("id",id).put("image",jpeg));}catch(Exception ignored){}});
    }
    void halt() {
        if(!running){stopSelf();return;}
        running=false; connected=false; task=null; current=null;
        if(AppControlService.instance!=null)AppControlService.instance.disarm();
        try {worker.execute(()->{try{if(session!=null)call("/phone/stop",credentials());}catch(Exception ignored){}});}catch(Exception ignored){}
        stopForeground(true); stopSelf();
    }
    public void onDestroy() {
        running=false; connected=false; task=null; if(current==this)current=null;
        unregisterReceiver(off); worker.shutdown(); super.onDestroy();
    }
}
