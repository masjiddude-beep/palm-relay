package com.palmrelay.mobile;

import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.widget.*;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;

public final class UpdateActivity extends Activity {
    static final long MAX_BYTES=200L*1024*1024;
    ExecutorService worker=Executors.newSingleThreadExecutor();
    volatile boolean cancelled;
    TextView state,details; Button download,install;
    File verified; String url,packageName,hash;
    boolean selfUpdate; long expectedVersion;
    public void onCreate(Bundle b){
        super.onCreate(b);
        LinearLayout layout=new LinearLayout(this);layout.setOrientation(LinearLayout.VERTICAL);layout.setPadding(28,28,28,28);setContentView(layout);
        state=new TextView(this);state.setTextSize(24);layout.addView(state);
        details=new TextView(this);layout.addView(details);
        download=new Button(this);download.setText("Download and verify");layout.addView(download);
        install=new Button(this);install.setText("Open Android installer");install.setEnabled(false);layout.addView(install);
        Button cancel=new Button(this);cancel.setText("Close");layout.addView(cancel);cancel.setOnClickListener(v->finish());
        try{
            JSONObject j=new JSONObject(getIntent().getStringExtra("update"));
            if(j.length()!=3)throw new Exception();
            url=j.getString("url");hash=j.getString("sha256");packageName=j.getString("package");
            checkUrl(url);
            selfUpdate=getIntent().getBooleanExtra("self_update",false);
            expectedVersion=getIntent().getLongExtra("version_code",-1);
            if(!hash.matches("[a-f0-9]{64}")||!packageName.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+"))throw new Exception();
            PackageInfo installed=getPackageManager().getPackageInfo(packageName,0);
            if(selfUpdate){
                if(!getPackageName().equals(packageName)||!ReleaseUpdatePolicy.valid(installed.getLongVersionCode(),expectedVersion,
                    getIntent().getStringExtra("version_name"),packageName,url,hash))throw new SecurityException();
                state.setText("Update Palm Relay");details.setText("Version "+getIntent().getStringExtra("version_name")+" · Your pairing and AI connectors stay the same.");
            }else{
                if(packageName.equals(getPackageName()))throw new SecurityException();
                state.setText("Update installed app");details.setText(packageName+"\n\n"+url+"\n\nSHA-256: "+hash);
            }
            download.setOnClickListener(v->beginDownload());
            install.setOnClickListener(v->launchInstaller());
            if(selfUpdate)beginDownload();
        }catch(Exception e){state.setText("Invalid or unavailable update");download.setEnabled(false);}
    }
    private void beginDownload(){
        download.setEnabled(false);state.setText("Downloading and verifying…");worker.execute(this::verify);
    }
    private boolean available(){return !cancelled&&(selfUpdate||RelayService.current!=null);}
    static URL checkUrl(String value)throws Exception{
        URI uri=new URI(value);
        if(!"https".equals(uri.getScheme())||uri.getHost()==null||uri.getUserInfo()!=null||uri.getFragment()!=null||value.contains("\\"))throw new SecurityException();
        return uri.toURL();
    }
    void verify(){
        File temp=null;
        try{
            File dir=new File(getCacheDir(),"verified");dir.mkdirs();
            // No unverified bytes are ever exposed by the provider.
            temp=File.createTempFile("download-",".apk",getCacheDir());
            URL current=checkUrl(url);HttpURLConnection c=null;
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            long total=0;
            try{
                for(int n=0;n<5;n++){
                    if(selfUpdate&&!ReleaseUpdatePolicy.trustedDownload(current.toString()))throw new SecurityException();
                    c=(HttpURLConnection)current.openConnection();c.setInstanceFollowRedirects(false);c.setConnectTimeout(15000);c.setReadTimeout(15000);
                    int code=c.getResponseCode();
                    if(code==200)break;
                    String next=c.getHeaderField("Location");c.disconnect();c=null;
                    if(code<300||code>=400||next==null)throw new IOException();
                    current=checkUrl(new URL(current,next).toString());
                }
                if(c==null||c.getResponseCode()!=200||c.getContentLengthLong()>MAX_BYTES)throw new IOException();
                try(InputStream in=c.getInputStream();OutputStream out=new FileOutputStream(temp)){
                    byte[] buffer=new byte[16384];int count;
                    while((count=in.read(buffer))!=-1){
                        if(!available())throw new IOException();
                        total+=count;if(total>MAX_BYTES)throw new IOException();digest.update(buffer,0,count);out.write(buffer,0,count);
                    }
                }
            }finally{if(c!=null)c.disconnect();}
            StringBuilder actual=new StringBuilder();for(byte x:digest.digest())actual.append(String.format(Locale.US,"%02x",x&255));
            if(!MessageDigest.isEqual(hash.getBytes(java.nio.charset.StandardCharsets.US_ASCII),actual.toString().getBytes(java.nio.charset.StandardCharsets.US_ASCII)))throw new SecurityException();
            PackageManager pm=getPackageManager();
            PackageInfo currentInfo=pm.getPackageInfo(packageName,PackageManager.GET_SIGNING_CERTIFICATES);
            PackageInfo newInfo=pm.getPackageArchiveInfo(temp.getAbsolutePath(),PackageManager.GET_SIGNING_CERTIFICATES);
            if(newInfo==null||!packageName.equals(newInfo.packageName)||currentInfo.signingInfo==null||newInfo.signingInfo==null||newInfo.getLongVersionCode()<=currentInfo.getLongVersionCode())throw new SecurityException();
            if(selfUpdate&&newInfo.getLongVersionCode()!=expectedVersion)throw new SecurityException();
            if(!new HashSet<>(Arrays.asList(currentInfo.signingInfo.getApkContentsSigners())).equals(new HashSet<>(Arrays.asList(newInfo.signingInfo.getApkContentsSigners()))))throw new SecurityException();
            if(!available())throw new IOException();
            File ready=new File(dir,UUID.randomUUID().toString()+".apk");
            if(!temp.renameTo(ready))throw new IOException();
            runOnUiThread(()->{if(cancelled){ready.delete();return;}verified=ready;state.setText("Verified update ready");install.setEnabled(true);
                if(selfUpdate&&hasWindowFocus())launchInstaller();});
        }catch(Exception e){runOnUiThread(()->{state.setText("Update rejected or download failed");download.setEnabled(true);});}
        finally{if(temp!=null)temp.delete();}
    }
    void launchInstaller(){
        if(verified==null||!verified.isFile()||!available()){state.setText("Update unavailable");return;}
        if(selfUpdate){
            // Stop any outstanding local consent before Android replaces this process.
            AppControlService control=AppControlService.instance;if(control!=null)control.disarm();
        }
        if(!getPackageManager().canRequestPackageInstalls()){
            startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+getPackageName())));
            state.setText("Allow installs for Palm Relay, then return and tap Open Android installer.");return;
        }
        Uri uri=Uri.parse("content://com.palmrelay.mobile.update/"+verified.getName());
        Intent i=new Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try{startActivity(i);state.setText("Review and confirm the Android installer");}catch(Exception e){state.setText("Android installer unavailable");}
    }
    protected void onDestroy(){cancelled=true;worker.shutdownNow();super.onDestroy();}
}
