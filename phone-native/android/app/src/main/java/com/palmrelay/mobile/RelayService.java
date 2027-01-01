package com.palmrelay.mobile;

import android.app.*;
import android.content.*;
import android.os.*;
import org.json.*;
import java.net.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

public class RelayService extends Service {
    static volatile RelayService current;
    static volatile String lastMessage="";
    volatile boolean connected;
    volatile long fastUntil;
    volatile long backgroundUntil;
    private volatile String foregroundNotice="";
    private long lastPoll;
    volatile boolean pauseRequested;
    final AtomicLong generation=new AtomicLong();
    volatile JSONObject task;
    volatile String state = "Connecting";
    volatile boolean running;
    String endpoint, token, session;
    long deadline;
    final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
    final Handler ui = new Handler(Looper.getMainLooper());
    final BroadcastReceiver off = new BroadcastReceiver() {
        public void onReceive(Context c, Intent i) { pauseRequested=true; invalidateControl(); update("Available when unlocked"); }
    };
    public IBinder onBind(Intent i) { return null; }
    public void onCreate() {
        super.onCreate();
        registerReceiver(off,new IntentFilter(Intent.ACTION_SCREEN_OFF));
        NotificationManager nm=getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("relay","Palm Relay session",NotificationManager.IMPORTANCE_LOW));
        nm.createNotificationChannel(new NotificationChannel("relay-results","Palm Relay completed jobs",NotificationManager.IMPORTANCE_DEFAULT));
    }
    Notification notice(String s) {
        PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent stop=PendingIntent.getService(this,1,new Intent(this,RelayService.class).setAction("STOP"),PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this,"relay").setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("Palm Relay").setContentText(s).setContentIntent(open).addAction(android.R.drawable.ic_menu_close_clear_cancel,"Stop",stop).setOngoing(true).setVisibility(Notification.VISIBILITY_PRIVATE).build();
    }
    void update(String s) { if(s.equals(state))return; state=s; if(running) getSystemService(NotificationManager.class).notify(17,notice(s)); }
    // Called on the UI thread when an approval, grant or Auto Mode changes.
    // The foreground-service notification is the non-blocking status and Stop control.
    void controlNotice(String message){
        if(message.equals(foregroundNotice))return;
        foregroundNotice=message;refreshAvailableNotice();
    }
    private void refreshAvailableNotice(){
        if(!running||!connected||pauseRequested)return;
        String local=foregroundNotice;
        update(backgroundUntil>SystemClock.elapsedRealtime()?"Background Mode • AI working":
            !local.isEmpty()?local:task==null?"Available — waiting for AI requests":"Request waiting — tap to review");
    }
    boolean unlocked(){return getSystemService(PowerManager.class).isInteractive()&&!getSystemService(KeyguardManager.class).isDeviceLocked();}
    private void invalidateControl(){
        generation.incrementAndGet();connected=false;task=null;foregroundNotice="";
        if(Looper.myLooper()==Looper.getMainLooper()){if(AppControlService.instance!=null)AppControlService.instance.disarm();}
        else ui.post(()->{if(AppControlService.instance!=null)AppControlService.instance.disarm();});
    }
    private void closeSession(){
        String prior=session;session=null;
        if(prior!=null)try{call("/phone/stop",new JSONObject().put("session",prior));}catch(Exception ignored){}
    }
    public int onStartCommand(Intent i,int f,int id) {
        if(i==null || "STOP".equals(i.getAction())) { halt(); return START_NOT_STICKY; }
        if(running) return START_NOT_STICKY;
        endpoint=i.getStringExtra("endpoint"); token=i.getStringExtra("token");
        running=true; connected=false; lastMessage=""; current=this; deadline=SystemClock.elapsedRealtime()+1800000;
        startForeground(17,notice("Connecting"));
        worker.scheduleWithFixedDelay(()->{
            if(!running)return;
            if(pauseRequested||!unlocked()){
                boolean mustReset=pauseRequested||session!=null||connected;
                pauseRequested=false;if(mustReset){invalidateControl();closeSession();}
                if(!unlocked()){update("Available when unlocked");return;}
            }
            if(session!=null&&SystemClock.elapsedRealtime()>=deadline){invalidateControl();closeSession();}
            try{
                long now=SystemClock.elapsedRealtime();
                if(session!=null&&connected&&now>=fastUntil&&now-lastPoll<2800)return;
                long epoch=generation.get();
                if(session==null){
                    session=call("/phone/begin",new JSONObject()).getString("session");
                    deadline=SystemClock.elapsedRealtime()+1800000;
                }
                if(!running||pauseRequested||!unlocked()||epoch!=generation.get()){closeSession();return;}
                lastPoll=SystemClock.elapsedRealtime();
                JSONObject incoming=call("/phone/poll",credentials()).optJSONObject("task");
                if(!running||pauseRequested||!unlocked()||epoch!=generation.get()){closeSession();return;}
                JSONObject prior=task;
                task=incoming;connected=true;
                if(incoming!=null&&(prior==null||!incoming.optString("id").equals(prior.optString("id"))))
                    ui.post(()->{if(AppControlService.instance!=null&&epoch==generation.get())AppControlService.instance.newTask();});
                refreshAvailableNotice();
            }catch(Exception e){
                boolean hadSession=session!=null||connected;
                invalidateControl();closeSession();
                if(!hadSession){lastMessage="Could not connect. Confirm your pairing code in ChatGPT, then try again.";ui.post(this::halt);}
                else{lastMessage="Connection interrupted; reconnecting.";update("Reconnecting — access stopped");}
            }
        },0,300,TimeUnit.MILLISECONDS);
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
        if(!running||!connected||!unlocked()){result.done(false);return;}
        long epoch=generation.get();
        worker.execute(()->{
            boolean ok=false;
            try {
                if(running && connected && unlocked() && epoch==generation.get() && task!=null && task.toString().equals(displayed.toString())) {
                    JSONObject reply=call(approve?"/phone/claim":"/phone/decline",credentials().put("id",displayed.getString("id")));
                    ok=running && connected && unlocked() && epoch==generation.get() && reply.getString("state").equals(approve?"claimed":"declined")
                        && reply.getString("id").equals(displayed.getString("id"))
                        && reply.getString("action").equals(displayed.getString("action"))
                        && reply.getString("value").equals(displayed.getString("value"))
                        && reply.optString("plugin_id").equals(displayed.optString("plugin_id"));
                    task=null;
                }
            } catch(Exception ignored){}
            boolean accepted=ok; ui.post(()->result.done(accepted && running && connected && unlocked() && epoch==generation.get()));
        });
    }
    void result(String id,boolean launched) {
        if(!running||!connected||!unlocked())return;
        long epoch=generation.get();
        worker.execute(()->{try{if(epoch!=generation.get()||!unlocked())return;call("/phone/result",credentials().put("id",id).put("state",launched?"launched":"failed"));}catch(Exception ignored){}});
    }
    void failure(String id,String reason) {
        if(!running||!connected||!unlocked())return;
        long epoch=generation.get();
        worker.execute(()->{try{if(epoch!=generation.get()||!unlocked())return;call("/phone/failure",credentials().put("id",id).put("reason",reason));}
            catch(Exception ignored){if(epoch==generation.get()&&unlocked())try{call("/phone/result",credentials().put("id",id).put("state","failed"));}catch(Exception unused){}}});
    }
    void screenResult(String id,String jpeg,String pkg) {
        if(!running||!connected||!unlocked())return;
        long epoch=generation.get();
        worker.execute(()->{try{if(epoch!=generation.get()||!unlocked())return;call("/phone/screen_result",credentials().put("id",id).put("image",jpeg).put("package",pkg));}
            catch(Exception ignored){if(epoch==generation.get()&&unlocked())try{call("/phone/failure",credentials().put("id",id).put("reason","upload_failed"));}catch(Exception unused){}}});
    }
    void backgroundNotice(String message){
        PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n=new Notification.Builder(this,"relay-results").setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Palm Relay").setContentText(message).setContentIntent(open).setAutoCancel(true).setVisibility(Notification.VISIBILITY_PRIVATE).build();
        getSystemService(NotificationManager.class).notify(18,n);
    }
    void backgroundResult(String id,JSONObject result){
        if(!running||!connected||!unlocked())return;
        long epoch=generation.get();
        worker.execute(()->{try{if(epoch!=generation.get()||!unlocked())return;
            call("/phone/background_result",credentials().put("id",id).put("result",result));
        }catch(Exception ignored){if(epoch==generation.get()&&unlocked())try{call("/phone/failure",credentials().put("id",id).put("reason","upload_failed"));}catch(Exception unused){}}});
    }
    void halt() {
        getSharedPreferences("availability",MODE_PRIVATE).edit().putBoolean("enabled",false).apply();
        if(!running){stopSelf();return;}
        running=false; invalidateControl(); current=null;
        if(AppControlService.instance!=null)AppControlService.instance.disarm();
        try {worker.execute(this::closeSession);}catch(Exception ignored){}
        stopForeground(true); stopSelf();
    }
    public void onDestroy() {
        running=false; connected=false; task=null; if(current==this)current=null;
        unregisterReceiver(off); worker.shutdown(); super.onDestroy();
    }
}
