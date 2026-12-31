package com.palmrelay.mobile;
import android.app.*;
import android.graphics.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import android.util.Base64;

// The snapshot is held only in memory until the owner visually approves it.
public final class ScreenReviewActivity extends Activity {
    static Bitmap pending;
    static RelayService service;
    static String taskId,target;
    static long deadline;
    static synchronized void offer(Bitmap b,RelayService s,String id,String pkg){
        if(pending!=null)pending.recycle();pending=b;service=s;taskId=id;target=pkg;deadline=SystemClock.elapsedRealtime()+15000;
        new Handler(Looper.getMainLooper()).postDelayed(()->{synchronized(ScreenReviewActivity.class){if(pending==b){pending.recycle();pending=null;service=null;s.result(id,false);}}},15000);
    }
    private Bitmap image;
    private RelayService relay;
    private String id,pkg;
    private long expires;
    private boolean sent;
    @Override public void onCreate(Bundle b){
        super.onCreate(b);getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        synchronized(ScreenReviewActivity.class){
            image=pending;pending=null;relay=service;service=null;id=taskId;pkg=target;expires=deadline;
        }
        if(image==null||relay==null||RelayService.current!=relay||SystemClock.elapsedRealtime()>=expires){finish();return;}
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);setContentView(root);
        TextView label=new TextView(this);label.setText("Review the screenshot. Share only if there is no private information. This expires automatically.");root.addView(label);
        ImageView iv=new ImageView(this);iv.setImageBitmap(image);iv.setScaleType(ImageView.ScaleType.FIT_CENTER);root.addView(iv,new LinearLayout.LayoutParams(-1,0,1));
        Button share=new Button(this);share.setText("Share screenshot with paired chat");root.addView(share);
        Button decline=new Button(this);decline.setText("Discard");root.addView(decline);decline.setOnClickListener(v->finish());
        share.setOnClickListener(v->{
            if(sent||SystemClock.elapsedRealtime()>=expires||RelayService.current!=relay||!hasWindowFocus()){finish();return;}
            try{
                float ratio=Math.min(1f,720f/Math.max(image.getWidth(),image.getHeight()));
                Bitmap scaled=Bitmap.createScaledBitmap(image,(int)(image.getWidth()*ratio),(int)(image.getHeight()*ratio),true);
                ByteArrayOutputStream out=new ByteArrayOutputStream();
                for(int q=75;q>=25;q-=10){out.reset();scaled.compress(Bitmap.CompressFormat.JPEG,q,out);if(out.size()<=95000)break;}
                if(scaled!=image)scaled.recycle();
                if(out.size()>95000)throw new Exception();
                sent=true;relay.screenResult(id,Base64.encodeToString(out.toByteArray(),Base64.NO_WRAP),pkg);finish();
            }catch(Exception e){finish();}
        });
        new Handler(Looper.getMainLooper()).postDelayed(()->{if(!sent)finish();},Math.max(0,expires-SystemClock.elapsedRealtime()));
    }
    @Override protected void onDestroy(){if(!sent&&relay!=null)relay.result(id,false);if(image!=null)image.recycle();super.onDestroy();}
}
