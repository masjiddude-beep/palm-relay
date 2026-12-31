package com.palmrelay.mobile;
import android.accessibilityservice.*;
import android.app.KeyguardManager;
import android.content.Intent;
import android.graphics.*;
import android.os.*;
import android.view.*;
import android.view.accessibility.*;
import android.widget.*;
import org.json.*;
import java.util.*;

// Only operates while the owner explicitly arms a launcher app and approves each
// action from a visible overlay. No background recording, global actions, or password-field input.
public final class AppControlService extends AccessibilityService {
    static volatile AppControlService instance;
    private String target;
    private long expires;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private LinearLayout overlay;
    private TextView prompt;
    private Button yes,no;
    private JSONObject proposed;
    private boolean busy;
    final Runnable tick=new Runnable(){public void run(){refresh();ui.postDelayed(this,500);}};
    static boolean isControl(String a){return Arrays.asList("screen","tap","swipe","type_text").contains(a);}
    static boolean allowedPackage(String p){
        if(p==null||!p.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+"))return false;
        String low=p.toLowerCase(Locale.ROOT);
        // Fail closed on system surfaces and obvious sensitive categories. Owner
        // still chooses an app; package naming alone cannot identify sensitive screens.
        return !low.startsWith("com.android.")&&!low.startsWith("android.")&&!low.startsWith("com.google.android.permission")&&!low.startsWith("com.samsung.android.")&&!low.startsWith("com.sec.android.")&&!low.startsWith("com.palmrelay.")&&!low.contains("bank")&&!low.contains("wallet")&&!low.contains("password")&&!low.contains("authenticator")&&!low.contains("settings")&&!low.contains("packageinstaller")&&!low.contains("systemui")&&!low.contains("launcher");
    }
    @Override protected void onServiceConnected(){instance=this;wm=getSystemService(WindowManager.class);ui.post(tick);}
    boolean arm(String p){
        disarm();if(!allowedPackage(p)||RelayService.current==null)return false;
        target=p;expires=SystemClock.elapsedRealtime()+300000;return true;
    }
    String armedPackage(){return target!=null&&SystemClock.elapsedRealtime()<expires?target:null;}
    void disarm(){target=null;expires=0;proposed=null;hide();}
    private boolean safe(){
        if(target==null||RelayService.current==null||!RelayService.current.running||SystemClock.elapsedRealtime()>=expires||getSystemService(KeyguardManager.class).isDeviceLocked()||!getSystemService(PowerManager.class).isInteractive())return false;
        AccessibilityNodeInfo root=getRootInActiveWindow();
        if(root==null)return false;
        try {
            if(!target.contentEquals(root.getPackageName())||root.isPassword()||containsPassword(root,0,new int[]{0}))return false;
            // No other interactive application/system window may cover the target.
            for(AccessibilityWindowInfo w:getWindows()){
                if(w.getType()==AccessibilityWindowInfo.TYPE_INPUT_METHOD||w.getType()==AccessibilityWindowInfo.TYPE_SYSTEM){
                    if(w.isActive()||w.isFocused())return false;
                }
                if(w.getType()==AccessibilityWindowInfo.TYPE_APPLICATION && (w.isActive()||w.isFocused())){
                    AccessibilityNodeInfo r=w.getRoot();
                    try{if(r==null||!target.contentEquals(r.getPackageName()))return false;}finally{if(r!=null)r.recycle();}
                }
            }
            return true;
        }finally{root.recycle();}
    }
    boolean containsPassword(AccessibilityNodeInfo node,int depth,int[] count){
        if(++count[0]>1000||depth>35)return true;
        if(node.isPassword())return true;
        for(int n=0;n<node.getChildCount();n++){AccessibilityNodeInfo child=node.getChild(n);if(child!=null)try{if(containsPassword(child,depth+1,count))return true;}finally{child.recycle();}}
        return false;
    }
    private void refresh(){
        if(target==null){hide();return;}
        if(RelayService.current==null||SystemClock.elapsedRealtime()>=expires){disarm();return;}
        if(!safe()){hide();return;}
        if(busy)return;
        RelayService relay=RelayService.current;
        JSONObject t=relay==null?null:relay.task;
        if(t!=null&&isControl(t.optString("action"))){
            try{JSONObject spec=new JSONObject(t.optString("value"));if(!target.equals(spec.optString("package")))t=null;}catch(Exception e){t=null;}
        }else t=null;
        proposed=t;
        if(overlay==null)show();
        if(overlay==null)return;
        prompt.setText(t==null?"Palm Relay active • "+target:"Review "+t.optString("action")+"\n"+t.optString("value"));
        yes.setVisibility(t==null?View.GONE:View.VISIBLE);no.setVisibility(t==null?View.GONE:View.VISIBLE);
    }
    private void show(){
        try{
            overlay=new LinearLayout(this);overlay.setOrientation(LinearLayout.VERTICAL);overlay.setPadding(18,12,18,12);overlay.setBackgroundColor(0xee18343d);
            prompt=new TextView(this);prompt.setTextColor(Color.WHITE);overlay.addView(prompt);
            LinearLayout row=new LinearLayout(this);overlay.addView(row);
            yes=new Button(this);yes.setText("Approve");row.addView(yes);yes.setOnClickListener(v->decide(true));
            no=new Button(this);no.setText("Decline");row.addView(no);no.setOnClickListener(v->decide(false));
            Button stop=new Button(this);stop.setText("Stop");row.addView(stop);stop.setOnClickListener(v->disarm());
            WindowManager.LayoutParams p=new WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT,WindowManager.LayoutParams.WRAP_CONTENT,WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE|WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,PixelFormat.TRANSLUCENT);
            p.gravity=Gravity.TOP;wm.addView(overlay,p);
        }catch(Exception e){overlay=null;}
    }
    private void hide(){if(overlay!=null){try{wm.removeViewImmediate(overlay);}catch(Exception ignored){}overlay=null;}}
    private void decide(boolean approved){
        if(busy||proposed==null||!safe())return;
        JSONObject task=proposed;RelayService relay=RelayService.current;busy=true;
        relay.decide(task,approved,ok->{
            if(!ok||!approved){busy=false;return;}
            hide();
            ui.postDelayed(()->execute(relay,task),300);
        });
    }
    private void execute(RelayService relay,JSONObject task){
        String id=task.optString("id");
        try{
            if(RelayService.current!=relay||!safe())throw new SecurityException();
            JSONObject spec=new JSONObject(task.getString("value"));
            if(!target.equals(spec.getString("package")))throw new SecurityException();
            String action=task.getString("action");
            if("screen".equals(action)){
                if(Build.VERSION.SDK_INT<30)throw new SecurityException();
                captureScreen(relay,id);
                return;
            }
            if("type_text".equals(action)){
                String text=spec.getString("text");if(text.isEmpty()||text.length()>300||text.chars().anyMatch(c->c<32||c==127))throw new SecurityException();
                AccessibilityNodeInfo focus=findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
                if(focus==null)throw new SecurityException();
                boolean changed=false;
                try{
                    if(!target.contentEquals(focus.getPackageName())||focus.isPassword()||!focus.isEditable()||!focus.isVisibleToUser())throw new SecurityException();
                    Bundle args=new Bundle();args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,text);
                    changed=focus.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,args);
                }finally{focus.recycle();}
                relay.result(id,changed);busy=false;return;
            }
            android.util.DisplayMetrics dm=new android.util.DisplayMetrics();wm.getDefaultDisplay().getRealMetrics(dm);
            float x=coord(spec,"x",dm.widthPixels),y=coord(spec,"y",dm.heightPixels);
            Path path=new Path();path.moveTo(x,y);long ms=80;
            if("swipe".equals(action)){path.lineTo(coord(spec,"x2",dm.widthPixels),coord(spec,"y2",dm.heightPixels));ms=400;}
            else if(!"tap".equals(action))throw new SecurityException();
            boolean sent=dispatchGesture(new GestureDescription.Builder().addStroke(new GestureDescription.StrokeDescription(path,0,ms)).build(),new GestureResultCallback(){
                public void onCompleted(GestureDescription g){relay.result(id,true);busy=false;}
                public void onCancelled(GestureDescription g){relay.result(id,false);busy=false;}
            },ui);
            if(!sent){relay.result(id,false);busy=false;}
        }catch(Exception e){relay.result(id,false);busy=false;}
    }
    // Called only after the SDK_INT >= 30 guard in execute().
    @android.annotation.TargetApi(30)
    private void captureScreen(RelayService relay,String id) {
        takeScreenshot(android.view.Display.DEFAULT_DISPLAY,getMainExecutor(),new TakeScreenshotCallback(){
                    public void onSuccess(ScreenshotResult r){
                        try{
                            if(!safe()||RelayService.current!=relay)throw new SecurityException();
                            Bitmap bitmap=Bitmap.wrapHardwareBuffer(r.getHardwareBuffer(),r.getColorSpace());
                            if(bitmap==null)throw new Exception();
                            Bitmap copy=bitmap.copy(Bitmap.Config.ARGB_8888,false);
                            if(copy==null)throw new Exception();
                            ScreenReviewActivity.offer(copy,relay,id,target);
                            startActivity(new Intent(AppControlService.this,ScreenReviewActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                        }catch(Exception e){relay.result(id,false);}
                        finally{r.getHardwareBuffer().close();busy=false;}
                    }
                    public void onFailure(int err){relay.result(id,false);busy=false;}
                });
    }
    private float coord(JSONObject spec,String key,int size)throws JSONException{
        double d=spec.getDouble(key);if(!Double.isFinite(d)||d<0.06||d>0.94)throw new SecurityException();return (float)(d*size);
    }
    public void onAccessibilityEvent(AccessibilityEvent e){}
    public void onInterrupt(){disarm();}
    public void onDestroy(){disarm();instance=null;ui.removeCallbacks(tick);super.onDestroy();}
}
