package com.palmrelay.mobile;

import android.content.*;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.webkit.MimeTypeMap;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import javax.net.ssl.HttpsURLConnection;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/** One approved GET, bounded size/time, writes a new file only after verification. */
final class BackgroundDownload {
    private final Context context;
    private final URI initial;
    private final String filename,expected,id;
    private final BooleanSupplier valid;
    private final AtomicBoolean cancelled=new AtomicBoolean();
    private volatile HttpsURLConnection connection;
    private final Handler main=new Handler(Looper.getMainLooper());
    interface Done {void done(JSONObject result);}
    BackgroundDownload(Context c,String id,JSONObject spec,BooleanSupplier valid)throws Exception{
        context=c.getApplicationContext();this.id=id;initial=BackgroundPolicy.uri(spec.getString("url"));
        filename=spec.getString("filename");expected=spec.getString("sha256");this.valid=valid;
        if(!BackgroundPolicy.filename(filename)||!BackgroundPolicy.checksum(expected)||Build.VERSION.SDK_INT<29)throw new SecurityException();
    }
    void start(Done done){
        new Thread(()->{JSONObject result=null;try{result=download();}catch(Exception ignored){}
            JSONObject finalResult=result;main.post(()->done.done(finalResult));
        },"palm-background-download").start();
    }
    void cancel(){cancelled.set(true);HttpsURLConnection c=connection;if(c!=null)c.disconnect();}
    private void check(long deadline){if(cancelled.get()||!valid.getAsBoolean()||SystemClock.elapsedRealtime()>=deadline)throw new SecurityException();}
    @android.annotation.TargetApi(29)
    private JSONObject download()throws Exception{
        long deadline=SystemClock.elapsedRealtime()+BackgroundPolicy.DOWNLOAD_MS;
        URI u=initial;ContentResolver resolver=context.getContentResolver();Uri dest=null;boolean committed=false;
        try{
            for(int redirects=0;redirects<=3;redirects++){
                check(deadline);BackgroundPolicy.checkPublicDns(u);check(deadline);
                HttpsURLConnection c=(HttpsURLConnection)u.toURL().openConnection();connection=c;
                c.setInstanceFollowRedirects(false);c.setConnectTimeout(8000);c.setReadTimeout(8000);
                c.setRequestMethod("GET");c.setRequestProperty("Accept-Encoding","identity");
                int status=c.getResponseCode();check(deadline);
                if(status>=300&&status<400){
                    String location=c.getHeaderField("Location");c.disconnect();connection=null;
                    if(location==null||redirects==3)throw new IOException("Redirect");
                    URI next=BackgroundPolicy.uri(u.resolve(location).toString());
                    if(!BackgroundPolicy.allowedDownloadRedirect(initial,next))throw new SecurityException();
                    u=next;continue;
                }
                if(status!=200||c.getContentLengthLong()>BackgroundPolicy.MAX_BYTES)throw new IOException("Download rejected");
                String name=id.substring(0,8)+"-"+filename;String ext=MimeTypeMap.getFileExtensionFromUrl(filename);
                String mime=MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.toLowerCase(Locale.ROOT));
                if(mime==null)mime="application/octet-stream";
                ContentValues cv=new ContentValues();cv.put(MediaStore.Downloads.DISPLAY_NAME,name);
                cv.put(MediaStore.Downloads.MIME_TYPE,mime);cv.put(MediaStore.Downloads.RELATIVE_PATH,"Download/Palm Relay/");
                cv.put(MediaStore.Downloads.IS_PENDING,1);
                dest=resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,cv);
                if(dest==null)throw new IOException("Storage unavailable");
                long count=0;MessageDigest digest=MessageDigest.getInstance("SHA-256");
                try(InputStream in=c.getInputStream();OutputStream out=resolver.openOutputStream(dest,"w")){
                    if(out==null)throw new IOException("Storage unavailable");
                    byte[] buf=new byte[32768];int n;
                    while((n=in.read(buf))!=-1){check(deadline);count+=n;if(count>BackgroundPolicy.MAX_BYTES)throw new IOException("Size limit");digest.update(buf,0,n);out.write(buf,0,n);}
                }
                check(deadline);
                StringBuilder hex=new StringBuilder();for(byte b:digest.digest())hex.append(String.format(Locale.ROOT,"%02x",b&255));
                String actual=hex.toString();if(count==0||!expected.isEmpty()&&!expected.equals(actual))throw new SecurityException();
                if(c.getContentLengthLong()>=0&&count!=c.getContentLengthLong())throw new IOException("Incomplete download");
                check(deadline);
                ContentValues ready=new ContentValues();ready.put(MediaStore.Downloads.IS_PENDING,0);
                if(resolver.update(dest,ready,null,null)!=1)throw new IOException("Could not publish");
                committed=true;
                return new JSONObject().put("filename",name).put("bytes",count).put("sha256",actual).put("verified",!expected.isEmpty());
            }
            throw new IOException("Redirect limit");
        }finally{
            HttpsURLConnection c=connection;connection=null;if(c!=null)c.disconnect();
            if(dest!=null&&!committed)try{resolver.delete(dest,null,null);}catch(Exception ignored){}
        }
    }
}
