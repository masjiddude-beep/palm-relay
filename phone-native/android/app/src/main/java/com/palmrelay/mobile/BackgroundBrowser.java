package com.palmrelay.mobile;

import android.app.Presentation;
import android.content.Context;
import android.graphics.*;
import android.hardware.display.*;
import android.media.*;
import android.os.*;
import android.webkit.*;
import java.io.*;
import java.net.URI;
import javax.net.ssl.HttpsURLConnection;
import java.util.concurrent.atomic.AtomicLong;
import java.nio.ByteBuffer;
import java.util.function.BooleanSupplier;

/** Experimental isolated, read-only web surface. Its own private display is
 * never a mirror, never a third-party app, and never receives global gestures. */
final class BackgroundBrowser {
    private static final int W=480,H=840;
    private final URI initial;
    private final BooleanSupplier valid;
    private final HandlerThread frames=new HandlerThread("palm-private-display-frames");
    private ImageReader reader;
    private VirtualDisplay display;
    private Presentation presentation;
    private WebView web;
    private volatile boolean closed,ready;
    private volatile String latest;
    private volatile long renderAfter;
    private volatile boolean pageFailed;
    private final AtomicLong fetched=new AtomicLong();
    BackgroundBrowser(Context c,String url,BooleanSupplier valid)throws Exception{
        initial=BackgroundPolicy.uri(url);this.valid=valid;
        try{
            frames.start();reader=ImageReader.newInstance(W,H,PixelFormat.RGBA_8888,2);
            reader.setOnImageAvailableListener(this::onFrame,new Handler(frames.getLooper()));
            DisplayManager dm=c.getSystemService(DisplayManager.class);
            display=dm.createVirtualDisplay("Palm Relay private browser",W,H,160,reader.getSurface(),
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY|DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION);
            if(display==null||!display.getDisplay().isValid())throw new IllegalStateException("Private display unavailable");
            presentation=new Presentation(c,display.getDisplay());
            web=new WebView(presentation.getContext());web.setBackgroundColor(Color.WHITE);
            WebSettings cfg=web.getSettings();
            cfg.setJavaScriptEnabled(false);cfg.setDomStorageEnabled(false);cfg.setAllowFileAccess(false);cfg.setAllowContentAccess(false);
            cfg.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);cfg.setGeolocationEnabled(false);
            cfg.setSupportMultipleWindows(false);cfg.setJavaScriptCanOpenWindowsAutomatically(false);
            cfg.setCacheMode(WebSettings.LOAD_NO_CACHE);
            CookieManager cookies=CookieManager.getInstance();cookies.setAcceptCookie(false);cookies.setAcceptThirdPartyCookies(web,false);
            web.setDownloadListener((u,ua,disposition,mime,len)->{}); // use the distinct, locally approved download job
            web.setWebViewClient(new WebViewClient(){
                @Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest q){return !allowed(q.getUrl().toString())||!"GET".equals(q.getMethod());}
                @Override public WebResourceResponse shouldInterceptRequest(WebView v,WebResourceRequest q){
                    if(!"GET".equals(q.getMethod())||!allowed(q.getUrl().toString()))return blocked();
                    try{return fetch(q.getUrl().toString());}
                    catch(Exception e){if(q.isForMainFrame())pageFailed=true;return blocked();}
                }
                @Override public void onPageStarted(WebView v,String u,Bitmap icon){ready=false;latest=null;if(!allowed(u)){pageFailed=true;v.stopLoading();}}
                @Override public void onPageFinished(WebView v,String u){if(allowed(u)&&!pageFailed){renderAfter=SystemClock.elapsedRealtime();latest=null;ready=true;v.postInvalidate();}}
                @Override public void onReceivedError(WebView v,WebResourceRequest q,WebResourceError e){if(q.isForMainFrame()){pageFailed=true;ready=false;latest=null;}}
                @Override public void onReceivedSslError(WebView v,SslErrorHandler handler,android.net.http.SslError e){handler.cancel();ready=false;latest=null;}
            });
            presentation.setContentView(web);presentation.setCancelable(false);presentation.show();
            navigate(url);
        }catch(Exception e){close();throw e;}
    }
    private boolean active(){return !closed&&valid.getAsBoolean();}
    private boolean allowed(String url){try{return active()&&BackgroundPolicy.sameOrigin(initial,BackgroundPolicy.uri(url));}catch(Exception e){return false;}}
    private WebResourceResponse blocked(){return new WebResourceResponse("text/plain","UTF-8",403,"Blocked",java.util.Collections.emptyMap(),new ByteArrayInputStream(new byte[0]));}
    // Intercept and fetch rather than returning null: the WebView never gets a
    // chance to follow an unapproved redirect, send cookies or submit a form.
    private WebResourceResponse fetch(String address)throws Exception{
        URI u=BackgroundPolicy.uri(address);
        for(int redirects=0;redirects<=3;redirects++){
            if(!active()||!BackgroundPolicy.sameOrigin(initial,u))throw new SecurityException();
            BackgroundPolicy.checkPublicDns(u);if(!active())throw new SecurityException();
            HttpsURLConnection c=(HttpsURLConnection)u.toURL().openConnection();
            try{
                c.setInstanceFollowRedirects(false);c.setConnectTimeout(5000);c.setReadTimeout(5000);
                c.setRequestMethod("GET");c.setRequestProperty("Accept-Encoding","identity");
                int status=c.getResponseCode();
                if(status>=300&&status<400){
                    String loc=c.getHeaderField("Location");if(loc==null||redirects==3)throw new IOException();
                    u=BackgroundPolicy.uri(u.resolve(loc).toString());continue;
                }
                if(status!=200||c.getContentLengthLong()>2*1024*1024)throw new IOException();
                String mime=c.getContentType();if(mime==null)mime="application/octet-stream";
                String[] parts=mime.split(";");mime=parts[0].trim();
                if(!mime.matches("[A-Za-z0-9.+-]+/[A-Za-z0-9.+-]+"))throw new IOException();
                String encoding="UTF-8";
                for(String part:parts)if(part.trim().toLowerCase(java.util.Locale.ROOT).startsWith("charset=")){
                    String enc=part.trim().substring(8).replace("\"","");
                    if(enc.matches("[A-Za-z0-9._-]{1,40}"))encoding=enc;
                }
                ByteArrayOutputStream data=new ByteArrayOutputStream();
                try(InputStream in=c.getInputStream()){
                    byte[] buf=new byte[16384];int n;
                    while((n=in.read(buf))!=-1){
                        if(!active()||data.size()+n>2*1024*1024||fetched.addAndGet(n)>12*1024*1024)throw new IOException();
                        data.write(buf,0,n);
                    }
                }
                if(!active())throw new SecurityException();
                java.util.Map<String,String> headers=new java.util.HashMap<>();
                headers.put("Cache-Control","no-store");headers.put("Content-Security-Policy","default-src 'self'; script-src 'none'; form-action 'none'; object-src 'none'; frame-src 'none'");
                return new WebResourceResponse(mime,encoding,200,"OK",headers,new ByteArrayInputStream(data.toByteArray()));
            }finally{c.disconnect();}
        }
        throw new IOException();
    }
    void navigate(String url){
        if(!allowed(url))throw new SecurityException();
        pageFailed=false;ready=false;latest=null;renderAfter=SystemClock.elapsedRealtime();web.loadUrl(url);
    }
    void scroll(int pixels){
        if(!active()||!ready||pixels==0||Math.abs(pixels)>1600)throw new SecurityException();
        latest=null;renderAfter=SystemClock.elapsedRealtime();web.scrollBy(0,pixels);web.postInvalidate();
    }
    String screenshot(){
        if(!active()||!ready||latest==null)throw new IllegalStateException("Private page not ready");
        return latest;
    }
    private void onFrame(ImageReader source){
        try(Image frame=source.acquireLatestImage()){
            if(frame==null||!active()||!ready)return;
            long now=SystemClock.elapsedRealtime();if(latest!=null||now<renderAfter)return;
            Image.Plane plane=frame.getPlanes()[0];int stride=plane.getRowStride(),pixel=plane.getPixelStride();
            if(pixel!=4||stride<W*4||stride%4!=0)return;
            ByteBuffer buffer=plane.getBuffer();ByteBuffer packed=ByteBuffer.allocate(W*H*4);
            for(int row=0;row<H;row++){ByteBuffer slice=buffer.duplicate();slice.position(row*stride);slice.limit(row*stride+W*4);packed.put(slice);}
            packed.flip();Bitmap cropped=Bitmap.createBitmap(W,H,Bitmap.Config.ARGB_8888);
            try{
                cropped.copyPixelsFromBuffer(packed);
                ByteArrayOutputStream jpeg=new ByteArrayOutputStream();
                for(int q=72;q>=22;q-=10){jpeg.reset();cropped.compress(Bitmap.CompressFormat.JPEG,q,jpeg);if(jpeg.size()<=95000)break;}
                if(jpeg.size()<=95000&&active()&&ready&&!pageFailed&&now>=renderAfter)latest=android.util.Base64.encodeToString(jpeg.toByteArray(),android.util.Base64.NO_WRAP);
            }finally{cropped.recycle();}
        }catch(Exception ignored){}
    }
    void close(){
        closed=true;ready=false;latest=null;
        if(web!=null){try{web.stopLoading();web.clearHistory();web.clearCache(true);if(presentation!=null)presentation.dismiss();web.destroy();}catch(Exception ignored){}web=null;}
        if(display!=null){display.release();display=null;}
        if(reader!=null){reader.close();reader=null;}
        frames.quitSafely();
    }
}
