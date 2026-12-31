package com.palmrelay.mobile;

import android.content.Context;
import org.json.JSONObject;
import java.io.*;
import java.net.*;

/** Read bounded public metadata, independent of the phone pairing and AI keys. */
final class SelfUpdate {
    final long versionCode;
    final String versionName,url,sha256;
    private SelfUpdate(long code,String name,String url,String hash){
        versionCode=code;versionName=name;this.url=url;sha256=hash;
    }
    static SelfUpdate check(Context context)throws Exception{
        long installed=context.getPackageManager().getPackageInfo(context.getPackageName(),0).getLongVersionCode();
        URL next=new URL(ReleaseUpdatePolicy.MANIFEST);
        HttpURLConnection c=null;
        try{
            for(int i=0;i<5;i++){
                if(!ReleaseUpdatePolicy.trustedDownload(next.toString()))throw new SecurityException();
                c=(HttpURLConnection)next.openConnection();
                c.setInstanceFollowRedirects(false);c.setConnectTimeout(6000);c.setReadTimeout(6000);
                int status=c.getResponseCode();
                if(status==200)break;
                if(status==404)return null;
                String location=c.getHeaderField("Location");c.disconnect();c=null;
                if(status<300||status>=400||location==null)throw new IOException();
                next=new URL(next,location);
            }
            if(c==null||c.getResponseCode()!=200||c.getContentLengthLong()>8192)throw new IOException();
            try(InputStream in=c.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){
                byte[] buffer=new byte[2048];int n;
                while((n=in.read(buffer))!=-1){if(out.size()+n>8192)throw new IOException();out.write(buffer,0,n);}
                JSONObject j=new JSONObject(out.toString("UTF-8"));
                long code=j.getLong("versionCode");
                String version=j.getString("versionName"),pkg=j.getString("package"),url=j.getString("url"),hash=j.getString("sha256");
                if(!ReleaseUpdatePolicy.valid(installed,code,version,pkg,url,hash))return null;
                return new SelfUpdate(code,version,url,hash);
            }
        }finally{if(c!=null)c.disconnect();}
    }
    String payload()throws Exception{return new JSONObject().put("url",url).put("sha256",sha256)
        .put("package",ReleaseUpdatePolicy.PACKAGE).toString();}
}
