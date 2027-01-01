package com.palmrelay.mobile;
import android.accessibilityservice.*;
import android.app.KeyguardManager;
import android.content.Intent;
import android.net.Uri;
import java.net.URI;
import java.io.ByteArrayOutputStream;
import android.graphics.*;
import android.os.*;
import android.view.*;
import android.view.accessibility.*;
import android.widget.*;
import org.json.*;
import java.util.*;

// Operates in a locally accepted app or phone-wide task grant; other actions need
// visible local approval. Background work is isolated and never records the main screen.
public final class AppControlService extends AccessibilityService {
    static volatile AppControlService instance;
    private String target;
    private long expires,armedGeneration;
    private SessionGrant grant;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private LinearLayout overlay;
    private TextView prompt;
    private Button yes,no;
    private JSONObject proposed;
    private boolean busy;
    private long consentRevision;
    private final AutoModeLease autoMode=new AutoModeLease();
    private boolean autoGrant;
    private BackgroundBrowser backgroundBrowser;
    private BackgroundDownload backgroundDownload;
    private boolean backgroundActive(){return backgroundBrowser!=null||backgroundDownload!=null;}
    private static boolean backgroundAction(String a){return Arrays.asList("background_navigate","background_scroll","background_screen").contains(a);}
    private static final long PHONE_TASK_MS=600000L;
    final Runnable tick=new Runnable(){public void run(){refresh();ui.postDelayed(this,500);}};
    void newTask(){refresh();}
    boolean autoModeActive(){
        RelayService r=RelayService.current;
        return ready(r)&&(autoGrant&&grant!=null&&SystemClock.elapsedRealtime()<expires||
            autoMode.active(SystemClock.elapsedRealtime(),r.generation.get(),true));
    }
    boolean armAutoMode(){
        RelayService r=RelayService.current;
        if(!ready(r)||grant!=null||target!=null||r.task!=null||busy)return false;
        if(!autoMode.arm(SystemClock.elapsedRealtime(),r.generation.get(),true))return false;
        r.fastUntil=autoMode.expires();return true;
    }
    static boolean isControl(String a){return Arrays.asList("screen","tap","swipe","type_text").contains(a);}
    static boolean allowedPackage(String p){
        if(p==null||!p.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+"))return false;
        String low=p.toLowerCase(Locale.ROOT);
        // Fail closed on system surfaces and obvious sensitive categories. Owner
        // still chooses an app; package naming alone cannot identify sensitive screens.
        if(low.equals("com.android.chrome")||low.equals("com.sec.android.app.sbrowser"))return true;
        return !low.startsWith("com.android.")&&!low.startsWith("android.")&&!low.startsWith("com.google.android.permission")&&!low.startsWith("com.google.android.gms")&&!low.startsWith("com.samsung.android.")&&!low.startsWith("com.sec.android.")&&!low.startsWith("com.palmrelay.")&&!low.contains("bank")&&!low.contains("wallet")&&!low.contains("password")&&!low.contains("authenticator")&&!low.contains("settings")&&!low.contains("packageinstaller")&&!low.contains("systemui")&&!low.contains("launcher");
    }
    @Override protected void onServiceConnected(){instance=this;wm=getSystemService(WindowManager.class);ui.post(tick);}
    boolean arm(String p){
        disarm();RelayService relay=RelayService.current;if(!allowedPackage(p)||relay==null||!relay.connected||!relay.unlocked())return false;
        target=p;armedGeneration=relay.generation.get();expires=SystemClock.elapsedRealtime()+300000;return true;
    }
    private String owner(JSONObject task){return task.isNull("plugin_id")?"owner":task.optString("plugin_id");}
    private boolean grantMatches(RelayService relay,JSONObject task){
        if(backgroundActive()||grant==null||!ready(relay))return false;
        try{
            String pkg=new JSONObject(task.getString("value")).getString("package");
            if("current".equals(pkg)&&"screen".equals(task.optString("action"))){if(!grant.phoneWide())return false;pkg=target;}
            return allowedPackage(pkg)&&grant.allows(owner(task),pkg,relay.generation.get(),SystemClock.elapsedRealtime());
        }catch(Exception e){return false;}
    }
    private boolean ready(RelayService relay){return relay!=null&&relay.running&&relay.connected&&relay.unlocked();}
    private String appName(String pkg){try{return getPackageManager().getApplicationLabel(getPackageManager().getApplicationInfo(pkg,0)).toString();}catch(Exception e){return pkg;}}
    private JSONObject assistance(JSONObject t){
        try{if(t==null||!isInvitation(t.optString("action")))return null;
            JSONObject spec=new JSONObject(t.getString("value"));String purpose=spec.getString("purpose");
            if(purpose.trim().isEmpty()||purpose.length()>160)return null;
            String action=t.optString("action");
            if("background_download".equals(action)){
                BackgroundPolicy.uri(spec.getString("url"));
                if(spec.length()!=4||!BackgroundPolicy.filename(spec.getString("filename"))||!BackgroundPolicy.checksum(spec.getString("sha256")))return null;
                return spec;
            }
            if("assist_background".equals(action)){
                BackgroundPolicy.uri(spec.getString("url"));
                return spec.length()==2?spec:null;
            }
            if("assist_phone".equals(action))return spec;
            String pkg=spec.getString("package");
            if(!allowedPackage(pkg)||getPackageManager().getLaunchIntentForPackage(pkg)==null)return null;
            return spec;
        }catch(Exception e){return null;}
    }
    static boolean isInvitation(String a){return "assist_session".equals(a)||"assist_phone".equals(a)||"assist_background".equals(a)||"background_download".equals(a);}
    String armedPackage(){if(backgroundActive())return "Background";return grant!=null&&grant.phoneWide()&&SystemClock.elapsedRealtime()<expires?"Phone":target!=null&&SystemClock.elapsedRealtime()<expires?target:null;}
    private boolean phoneGrant(RelayService r,JSONObject t){return !backgroundActive()&&grant!=null&&grant.phoneWide()&&ready(r)&&grant.activeFor(owner(t),r.generation.get(),SystemClock.elapsedRealtime());}
    private void refreshForeground(){
        if(backgroundActive()||grant==null||!grant.phoneWide())return;
        AccessibilityNodeInfo root=getRootInActiveWindow();String pkg=null;
        if(root!=null)try{CharSequence name=root.getPackageName();if(name!=null&&allowedPackage(name.toString()))pkg=name.toString();}finally{root.recycle();}
        target=pkg;
    }
    void disarm(){
        consentRevision++;autoMode.clear();autoGrant=false;target=null;grant=null;expires=0;proposed=null;
        if(backgroundDownload!=null){backgroundDownload.cancel();backgroundDownload=null;busy=false;}
        if(backgroundBrowser!=null){backgroundBrowser.close();backgroundBrowser=null;}
        RelayService r=RelayService.current;if(r!=null){r.fastUntil=0;r.backgroundUntil=0;r.controlNotice("");}hide();
    }
    private boolean safe(){
        RelayService relay=RelayService.current;
        if(target==null||!ready(relay)||armedGeneration!=relay.generation.get()||SystemClock.elapsedRealtime()>=expires)return false;
        AccessibilityNodeInfo root=getRootInActiveWindow();
        if(root==null)return false;
        try {
            if(!target.contentEquals(root.getPackageName())||root.isPassword()||containsPassword(root,0,new int[]{0}))return false;
            // No other interactive application/system window may cover the target.
            for(AccessibilityWindowInfo w:getWindows()){
                if(w.getType()==AccessibilityWindowInfo.TYPE_SYSTEM){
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
        RelayService relay=RelayService.current;
        if(!ready(relay)){disarm();return;}
        if((target!=null||grant!=null)&&(armedGeneration!=relay.generation.get()||SystemClock.elapsedRealtime()>=expires)){disarm();}
        if(busy)return;
        JSONObject t=relay.task;
        if(backgroundActive()){
            hide();proposed=null;
            if(t!=null){
                if(backgroundBrowser!=null&&backgroundAction(t.optString("action"))&&grant!=null&&grant.activeFor(owner(t),relay.generation.get(),SystemClock.elapsedRealtime())){
                    executeBackground(relay,t);
                }else{busy=true;relay.decide(t,false,ok->busy=false);}
            }
            return;
        }
        if(t!=null&&backgroundAction(t.optString("action"))){busy=true;relay.decide(t,false,ok->busy=false);return;}
        JSONObject invitation=assistance(t);
        if(t!=null&&isInvitation(t.optString("action"))&&invitation==null){busy=true;relay.decide(t,false,ok->busy=false);return;}
        if(invitation!=null){
            if(!"assist_background".equals(t.optString("action"))&&!"background_download".equals(t.optString("action"))&&grant==null&&target==null&&autoMode.consume(SystemClock.elapsedRealtime(),relay.generation.get(),relay.unlocked(),true)){
                proposed=t;decideInvitation(relay,t,invitation,true,true);return;
            }
            relay.controlNotice("Approval required • review popup");
            proposed=t;if(overlay==null)show();if(overlay==null)return;
            String pkg=invitation.optString("package"),who=t.optString("requested_by","Your AI");
            boolean entire="assist_phone".equals(t.optString("action"));
            if("assist_background".equals(t.optString("action"))||"background_download".equals(t.optString("action"))){
                boolean dl="background_download".equals(t.optString("action"));
                String host=BackgroundPolicy.uri(invitation.optString("url")).getHost();
                prompt.setText(who+" requests Background Mode\nTask: "+invitation.optString("purpose")+
                    "\nApproved host: "+host+(dl?"\nDownload: "+invitation.optString("filename")+"\n"+(invitation.optString("sha256").isEmpty()?"No expected checksum; actual SHA-256 is calculated.":"Verify expected SHA-256.")+
                    ("github.com".equalsIgnoreCase(host)?"\nGitHub release CDN redirects allowed.":""):"\nPrivate read-only browser; no sign-in, no main-screen access.")+
                    "\nYou can keep using your phone. Stop from the Palm Relay notification or lock the phone.");
                yes.setText("Allow");yes.setVisibility(View.VISIBLE);no.setVisibility(View.VISIBLE);return;
            }
            prompt.setText(who+" requests access to "+(entire?"your phone":appName(pkg))+"\nTask: "+invitation.optString("purpose")+"\nAllow "+(entire?"switching between permitted apps, viewing and routine interaction":"app viewing and routine interaction")+" for "+(entire?"up to 10 minutes":"5 minutes")+"? Routine control is included. Sensitive requests and Android confirmations still apply. Stop anytime.");
            yes.setText("Allow");yes.setVisibility(View.VISIBLE);no.setVisibility(View.VISIBLE);return;
        }
        refreshForeground();
        if(t!=null&&phoneGrant(relay,t)&&("open_app".equals(t.optString("action"))||"open_url".equals(t.optString("action")))){
            launchDuringGrant(relay,t);return;
        }
        if(target==null||!safe()){
            // Passive status belongs in the persistent notification, never on top of another app.
            proposed=null;hide();
            if(grant==null&&autoModeActive())relay.controlNotice("Auto Mode armed • Stop anytime");
            else if(grant!=null||target!=null)relay.controlNotice("AI access paused on this screen");
            else relay.controlNotice("");
            if(t!=null&&phoneGrant(relay,t)&&isControl(t.optString("action"))){
                failDuringGrant(relay,t,"protected_or_unavailable_window");
            }
            return;
        }
        relay.controlNotice((autoGrant?"Auto task active":grant!=null&&grant.phoneWide()?"Phone access active":"App access active")+" • "+appName(target));
        if(t!=null&&isControl(t.optString("action"))){
            try{JSONObject spec=new JSONObject(t.optString("value"));String requested=spec.optString("package");
                if(!target.equals(requested)&&!("screen".equals(t.optString("action"))&&"current".equals(requested)&&phoneGrant(relay,t))){
                    if(phoneGrant(relay,t)){failDuringGrant(relay,t,"window_changed");return;}t=null;
                }
            }catch(Exception e){t=null;}
        }else t=null;
        proposed=t;
        if(t!=null&&grantMatches(relay,t)&&routine(relay,t)){
            // The user's still-active app-specific invitation approved this routine step.
            submit(relay,t,true,true);return;
        }
        // Leave every pixel of the user's screen available when no approval is needed.
        if(t==null){hide();return;}
        relay.controlNotice("Approval required • review popup");
        if(overlay==null)show();if(overlay==null)return;
        prompt.setText("Review "+t.optString("action")+"\n"+t.optString("value"));
        yes.setText("Approve");yes.setVisibility(View.VISIBLE);no.setVisibility(View.VISIBLE);
    }
    private boolean routine(RelayService relay,JSONObject task){
        if(!safe()||!grantMatches(relay,task))return false;
        String action=task.optString("action");
        if("screen".equals(action)||"type_text".equals(action))return true;
        if("swipe".equals(action)){try{JSONObject v=new JSONObject(task.getString("value"));return Math.abs(v.getDouble("x")-v.getDouble("x2"))<=0.12&&Math.abs(v.getDouble("y")-v.getDouble("y2"))>=0.15;}catch(Exception e){return false;}}
        if(!"tap".equals(action))return false;
        try{
            JSONObject spec=new JSONObject(task.getString("value"));
            android.util.DisplayMetrics dm=new android.util.DisplayMetrics();wm.getDefaultDisplay().getRealMetrics(dm);
            int x=(int)coord(spec,"x",dm.widthPixels),y=(int)coord(spec,"y",dm.heightPixels);
            AccessibilityNodeInfo root=getRootInActiveWindow();if(root==null)return false;
            try{return routineTarget(root,x,y,0,new int[]{0})==1;}finally{root.recycle();}
        }catch(Exception e){return false;}
    }
    // A hit on the actual short control label is relevant. Text on an enclosing
    // chat bubble, article, or web page must not veto a nested download/link.
    // Unknown/unlabelled controls and consequential actions still require review.
    private int routineTarget(AccessibilityNodeInfo node,int x,int y,int depth,int[] visited){
        return hitControl(node,x,y,depth,visited)==1?1:0;
    }
    // -1 review, 0 no actionable evidence, 1 routine clickable, 2 short
    // routine text within a clickable ancestor (e.g. a link's inner text).
    private int hitControl(AccessibilityNodeInfo node,int x,int y,int depth,int[] visited){
        if(++visited[0]>600||depth>30)return -1;
        if(!node.isVisibleToUser())return 0;
        Rect r=new Rect();node.getBoundsInScreen(r);if(!r.contains(x,y))return 0;
        if(node.isPassword())return -1;
        boolean clickable=node.isEnabled()&&(node.isClickable()||node.isCheckable()||node.isEditable()||
            (node.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)));
        CharSequence t=node.getText(),d=node.getContentDescription();
        int label=TapPolicy.classify(t==null?null:t.toString(),d==null?null:d.toString());
        int childHit=0;
        for(int i=0;i<node.getChildCount();i++){
            AccessibilityNodeInfo child=node.getChild(i);
            if(child!=null)try{
                int result=hitControl(child,x,y,depth+1,visited);
                if(result<0)return -1;
                if(result==1)childHit=1;
                else if(result==2&&childHit==0)childHit=2;
            }finally{child.recycle();}
        }
        // A specific labelled clickable ancestor can still be a sensitive action;
        // non-clickable enclosing text is irrelevant when a nested control is hit.
        if(label==TapPolicy.REVIEW&&(clickable||childHit==0))return -1;
        if(childHit==1)return 1;
        if(clickable&&(label==TapPolicy.ROUTINE||childHit==2))return 1;
        if(clickable)return -1;
        return childHit==2||label==TapPolicy.ROUTINE?2:0;
    }
    private void show(){
        if(proposed==null)return; // Never create a passive, touch-blocking overlay.
        try{
            overlay=new LinearLayout(this);overlay.setOrientation(LinearLayout.VERTICAL);overlay.setPadding(18,12,18,12);overlay.setBackgroundColor(0xee18343d);
            prompt=new TextView(this);prompt.setTextColor(Color.WHITE);overlay.addView(prompt);
            LinearLayout row=new LinearLayout(this);overlay.addView(row);
            yes=new Button(this);yes.setText("Allow");yes.setFilterTouchesWhenObscured(true);row.addView(yes);yes.setOnClickListener(v->decide(true));
            no=new Button(this);no.setText("Decline");no.setFilterTouchesWhenObscured(true);row.addView(no);no.setOnClickListener(v->decide(false));
            Button stop=new Button(this);stop.setText("Stop");row.addView(stop);stop.setOnClickListener(v->{RelayService relay=RelayService.current;if(relay!=null)relay.halt();else disarm();});
            WindowManager.LayoutParams p=new WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT,WindowManager.LayoutParams.WRAP_CONTENT,WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE|WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,PixelFormat.TRANSLUCENT);
            p.gravity=Gravity.TOP;wm.addView(overlay,p);
        }catch(Exception e){overlay=null;}
    }
    private void hide(){if(overlay!=null){overlay.setVisibility(View.GONE);try{wm.removeViewImmediate(overlay);}catch(Exception ignored){}overlay=null;}}
    private void decide(boolean approved){
        if(busy||proposed==null)return;
        RelayService relay=RelayService.current;JSONObject task=proposed;
        if(!ready(relay))return;
        JSONObject invite=assistance(task);
        if(invite!=null){
            decideInvitation(relay,task,invite,approved,false);return;
        }
        if(!safe())return;
        submit(relay,task,approved,false);
    }
    private void decideInvitation(RelayService relay,JSONObject task,JSONObject invite,boolean approved,boolean automatic){
            long revision=consentRevision;
            busy=true;relay.decide(task,approved,ok->{
                busy=false;if(!ok||!approved)return;
                if(consentRevision!=revision){relay.failure(task.optString("id"),"window_changed");return;}
                String pkg=invite.optString("package");
                boolean launched=false;
                try{
                    if(!ready(relay))throw new SecurityException();
                    if("background_download".equals(task.optString("action"))){
                        disarm();armedGeneration=relay.generation.get();expires=SystemClock.elapsedRealtime()+BackgroundPolicy.DOWNLOAD_MS+5000;
                        grant=new SessionGrant(owner(task),"background",armedGeneration,expires);
                        relay.fastUntil=expires;relay.backgroundUntil=expires;hide();
                        long epoch=armedGeneration,limit=expires;
                        BackgroundDownload job=new BackgroundDownload(this,task.optString("id"),invite,
                            ()->relay.running&&relay.connected&&relay.unlocked()&&relay.generation.get()==epoch&&SystemClock.elapsedRealtime()<limit);
                        backgroundDownload=job;busy=true;
                        job.start(result->{
                            if(backgroundDownload!=job)return;
                            if(result!=null){relay.backgroundResult(task.optString("id"),result);relay.backgroundNotice("Download finished: "+invite.optString("filename"));}
                            else relay.failure(task.optString("id"),"action_rejected");
                            disarm();busy=false;
                        });
                        return;
                    }else if("assist_background".equals(task.optString("action"))){
                        disarm();armedGeneration=relay.generation.get();expires=SystemClock.elapsedRealtime()+BackgroundPolicy.BROWSER_MS;
                        grant=new SessionGrant(owner(task),"background",armedGeneration,expires);
                        relay.fastUntil=expires;relay.backgroundUntil=expires;hide();
                        long epoch=armedGeneration,limit=expires;
                        backgroundBrowser=new BackgroundBrowser(this,invite.getString("url"),
                            ()->relay.running&&relay.connected&&relay.unlocked()&&relay.generation.get()==epoch&&SystemClock.elapsedRealtime()<limit);
                        launched=true;
                    }else if("assist_phone".equals(task.optString("action"))){
                        disarm();armedGeneration=relay.generation.get();expires=SystemClock.elapsedRealtime()+PHONE_TASK_MS;
                        grant=new SessionGrant(owner(task),"*",armedGeneration,expires);relay.fastUntil=expires;refreshForeground();launched=true;
                    }else{
                        if(!arm(pkg))throw new SecurityException();
                        grant=new SessionGrant(owner(task),pkg,armedGeneration,expires);relay.fastUntil=expires;
                        Intent i=getPackageManager().getLaunchIntentForPackage(pkg);
                        if(i==null)throw new SecurityException();
                        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);startActivity(i);launched=true;
                    }
                }catch(Exception e){disarm();}
                if(launched)autoGrant=automatic;
                relay.result(task.optString("id"),launched);
            });
    }
    private void executeBackground(RelayService relay,JSONObject task){
        if(busy)return;busy=true;long rev=consentRevision;
        relay.decide(task,true,ok->{
            try{
                if(!ok)return;
                if(rev!=consentRevision||backgroundBrowser==null||grant==null||
                    !ready(relay)||!grant.activeFor(owner(task),relay.generation.get(),SystemClock.elapsedRealtime()))throw new SecurityException();
                JSONObject v=new JSONObject(task.getString("value"));String action=task.optString("action");
                if("background_screen".equals(action)){
                    relay.screenResult(task.optString("id"),backgroundBrowser.screenshot(),BackgroundPolicy.SCREEN_PACKAGE);
                }else{
                    if("background_navigate".equals(action))backgroundBrowser.navigate(v.getString("url"));
                    else if("background_scroll".equals(action))backgroundBrowser.scroll(v.getInt("pixels"));
                    else throw new SecurityException();
                    relay.result(task.optString("id"),true);
                }
            }catch(Exception e){if(ok)relay.failure(task.optString("id"),"action_rejected");}
            finally{busy=false;}
        });
    }
    private void launchDuringGrant(RelayService relay,JSONObject task){
        if(busy)return;busy=true;
        relay.decide(task,true,ok->{
            boolean started=false;
            try{
                if(!ok||!phoneGrant(relay,task))return;
                String a=task.getString("action"),v=task.getString("value");Intent i;
                if("open_app".equals(a)){if(!allowedPackage(v))throw new SecurityException();i=getPackageManager().getLaunchIntentForPackage(v);if(i==null)throw new SecurityException();}
                else if("open_url".equals(a)){
                    URI u=new URI(v);if(!"https".equals(u.getScheme())||u.getHost()==null||u.getUserInfo()!=null||v.contains("\\"))throw new SecurityException();
                    i=new Intent(Intent.ACTION_VIEW,Uri.parse(v)).addCategory(Intent.CATEGORY_BROWSABLE);
                }else throw new SecurityException();
                hide();i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);startActivity(i);started=true;
            }catch(Exception e){}
            finally{if(ok)relay.result(task.optString("id"),started);busy=false;}
        });
    }
    private void failDuringGrant(RelayService relay,JSONObject task,String reason){
        if(busy)return;busy=true;
        relay.decide(task,true,ok->{if(ok)relay.failure(task.optString("id"),reason);busy=false;});
    }
    private void submit(RelayService relay,JSONObject task,boolean approved,boolean automatic){
        if(busy)return;
        busy=true;relay.decide(task,approved,ok->{
            if(!ok||!approved){busy=false;return;}
            if(automatic&&(!grantMatches(relay,task)||!safe())){relay.failure(task.optString("id"),"protected_or_unavailable_window");busy=false;return;}
            boolean hadOverlay=overlay!=null;
            hide();long revision=consentRevision;
            ui.postDelayed(()->{
                if(revision!=consentRevision){relay.failure(task.optString("id"),"window_changed");busy=false;return;}
                execute(relay,task,automatic);
            },automatic?(hadOverlay?150:0):500);
        });
    }
    private void execute(RelayService relay,JSONObject task,boolean automatic){
        String id=task.optString("id");
        try{
            if(RelayService.current!=relay||!safe()||(automatic&&(!grantMatches(relay,task)||!routine(relay,task)))){
                relay.failure(id,"protected_or_unavailable_window");busy=false;return;
            }
            JSONObject spec=new JSONObject(task.getString("value"));
            String action=task.getString("action"),pkg=spec.getString("package");
            if(!target.equals(pkg)&&!("screen".equals(action)&&"current".equals(pkg)&&phoneGrant(relay,task))){
                relay.failure(id,"window_changed");busy=false;return;
            }
            if("screen".equals(action)){
                if(Build.VERSION.SDK_INT<30)throw new SecurityException();
                captureScreen(relay,task,automatic);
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
            Path path=new Path();path.moveTo(x,y);long ms=80;float x2=x,y2=y;
            if("swipe".equals(action)){x2=coord(spec,"x2",dm.widthPixels);y2=coord(spec,"y2",dm.heightPixels);path.lineTo(x2,y2);ms=400;}
            else if(!"tap".equals(action))throw new SecurityException();
            if(!targetPathSafe(x,y,x2,y2)){
                relay.failure(id,"protected_or_unavailable_window");busy=false;return;
            }
            boolean sent=dispatchGesture(new GestureDescription.Builder().addStroke(new GestureDescription.StrokeDescription(path,0,ms)).build(),new GestureResultCallback(){
                public void onCompleted(GestureDescription g){relay.result(id,true);busy=false;}
                public void onCancelled(GestureDescription g){relay.result(id,false);busy=false;}
            },ui);
            if(!sent){relay.result(id,false);busy=false;}
        }catch(Exception e){relay.failure(id,"action_rejected");busy=false;}
    }
    // Called only after the SDK_INT >= 30 guard in execute().
    @android.annotation.TargetApi(30)
    private void captureScreen(RelayService relay,JSONObject task,boolean automatic) {
        String id=task.optString("id");
        takeScreenshot(android.view.Display.DEFAULT_DISPLAY,getMainExecutor(),new TakeScreenshotCallback(){
                    public void onSuccess(ScreenshotResult r){
                        try{
                            if(!safe()||RelayService.current!=relay||(automatic&&!grantMatches(relay,task)))throw new SecurityException();
                            Bitmap bitmap=Bitmap.wrapHardwareBuffer(r.getHardwareBuffer(),r.getColorSpace());
                            if(bitmap==null)throw new Exception();
                            Bitmap copy=bitmap.copy(Bitmap.Config.ARGB_8888,false);
                            if(copy==null)throw new Exception();
                            if(automatic){
                                try{shareApprovedScreen(copy,relay,task);}finally{copy.recycle();}
                            }else{
                                ScreenReviewActivity.offer(copy,relay,id,target);
                                startActivity(new Intent(AppControlService.this,ScreenReviewActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                            }
                        }catch(Exception e){relay.failure(id,"capture_mask_failed");}
                        finally{r.getHardwareBuffer().close();busy=false;}
                    }
                    public void onFailure(int err){relay.failure(id,"capture_android_error");busy=false;}
                });
    }
    private void shareApprovedScreen(Bitmap bitmap,RelayService relay,JSONObject task) throws Exception{
        // Only the approved app's visible area is shared; other display areas are masked.
        if(!safe()||!grantMatches(relay,task))throw new SecurityException();
        AccessibilityNodeInfo root=getRootInActiveWindow();if(root==null)throw new SecurityException();
        Rect bounds=new Rect();try{root.getBoundsInScreen(bounds);}finally{root.recycle();}
        if(!bounds.intersect(0,0,bitmap.getWidth(),bitmap.getHeight()))throw new SecurityException();
        // Android's navigation/status/IME/overlay windows often intersect the
        // app bounds even on an ordinary screen. Mask them instead of aborting.
        List<Rect> masks=new ArrayList<>();boolean foundTarget=false;
        for(AccessibilityWindowInfo w:getWindows()){
            Rect wr=new Rect();w.getBoundsInScreen(wr);
            if(!wr.intersect(bounds))continue;
            boolean same=false;
            if(w.getType()==AccessibilityWindowInfo.TYPE_APPLICATION){
                AccessibilityNodeInfo n=w.getRoot();
                try{same=n!=null&&target.contentEquals(n.getPackageName());}finally{if(n!=null)n.recycle();}
            }
            if(same){foundTarget=true;}else masks.add(wr);
        }
        if(!foundTarget)throw new SecurityException();
        Bitmap masked=Bitmap.createBitmap(bitmap.getWidth(),bitmap.getHeight(),Bitmap.Config.ARGB_8888);
        try{
            Canvas c=new Canvas(masked);c.drawColor(Color.BLACK);c.drawBitmap(bitmap,bounds,bounds,null);
            Paint black=new Paint();black.setColor(Color.BLACK);
            for(Rect rect:masks)c.drawRect(rect,black);
            float ratio=Math.min(1f,720f/Math.max(masked.getWidth(),masked.getHeight()));
            Bitmap scaled=Bitmap.createScaledBitmap(masked,Math.max(1,(int)(masked.getWidth()*ratio)),Math.max(1,(int)(masked.getHeight()*ratio)),true);
            ByteArrayOutputStream out=new ByteArrayOutputStream();
            try{for(int q=75;q>=25;q-=10){out.reset();scaled.compress(Bitmap.CompressFormat.JPEG,q,out);if(out.size()<=95000)break;}}finally{if(scaled!=masked)scaled.recycle();}
            if(out.size()>95000||!safe()||!grantMatches(relay,task))throw new SecurityException();
            relay.screenResult(task.optString("id"),android.util.Base64.encodeToString(out.toByteArray(),android.util.Base64.NO_WRAP),target);
        }finally{masked.recycle();}
    }
    // Do not let a gesture cross into a split screen, keyboard, overlay or other
    // window. Android 11+ exposes each window's true touchable region and z-order.
    private boolean targetPathSafe(float x,float y,float x2,float y2){
        AccessibilityNodeInfo root=getRootInActiveWindow();if(root==null)return false;
        Rect bounds=new Rect();int windowId;
        try{
            if(!target.contentEquals(root.getPackageName()))return false;
            root.getBoundsInScreen(bounds);windowId=root.getWindowId();
        }finally{root.recycle();}
        if(bounds.isEmpty())return false;
        if(Build.VERSION.SDK_INT>=30)return regionPathSafe(bounds,windowId,x,y,x2,y2);
        // Pre-API 30 cannot expose the exact touchable region; retain fail-closed bounds checks.
        Rect area=new Rect((int)Math.min(x,x2),(int)Math.min(y,y2),(int)Math.max(x,x2)+1,(int)Math.max(y,y2)+1);
        if(!bounds.contains(area))return false;
        for(AccessibilityWindowInfo w:getWindows()){
            Rect r=new Rect();w.getBoundsInScreen(r);if(!Rect.intersects(area,r))continue;
            if(w.getType()!=AccessibilityWindowInfo.TYPE_APPLICATION)return false;
            AccessibilityNodeInfo n=w.getRoot();try{if(n==null||!target.contentEquals(n.getPackageName()))return false;}finally{if(n!=null)n.recycle();}
        }
        return true;
    }
    @android.annotation.TargetApi(30)
    private boolean regionPathSafe(Rect rootBounds,int targetId,float x,float y,float x2,float y2){
        List<GesturePathPolicy.Window> windows=new ArrayList<>();
        for(AccessibilityWindowInfo w:getWindows()){
            if(w.getDisplayId()!=Display.DEFAULT_DISPLAY)continue;
            boolean verified=false;
            if(w.getId()==targetId&&w.getType()==AccessibilityWindowInfo.TYPE_APPLICATION){
                AccessibilityNodeInfo n=w.getRoot();
                try{verified=n!=null&&target.contentEquals(n.getPackageName());}finally{if(n!=null)n.recycle();}
            }
            Region region=new Region();w.getRegionInScreen(region);
            List<GesturePathPolicy.Box> parts=new ArrayList<>();
            RegionIterator iterator=new RegionIterator(region);Rect r=new Rect();
            while(iterator.next(r)){
                if(parts.size()>=4096)return false;
                if(!r.isEmpty())parts.add(new GesturePathPolicy.Box(r.left,r.top,r.right,r.bottom));
            }
            // If an obscuring window has no reliable region, treat its bounds as
            // blocked. The target itself must have a nonempty touchable region.
            if(parts.isEmpty()&&w.getId()!=targetId){
                w.getBoundsInScreen(r);
                if(!r.isEmpty())parts.add(new GesturePathPolicy.Box(r.left,r.top,r.right,r.bottom));
            }
            windows.add(new GesturePathPolicy.Window(w.getId(),w.getLayer(),verified,parts));
        }
        GesturePathPolicy.Decision result=GesturePathPolicy.check(targetId,
            new GesturePathPolicy.Box(rootBounds.left,rootBounds.top,rootBounds.right,rootBounds.bottom),
            windows,x,y,x2,y2);
        return result==GesturePathPolicy.Decision.ALLOWED;
    }
    private float coord(JSONObject spec,String key,int size)throws JSONException{
        double d=spec.getDouble(key);if(!Double.isFinite(d)||d<0.06||d>0.94)throw new SecurityException();return (float)(d*size);
    }
    public void onAccessibilityEvent(AccessibilityEvent e){}
    public void onInterrupt(){disarm();}
    public void onDestroy(){disarm();instance=null;ui.removeCallbacks(tick);super.onDestroy();}
}
