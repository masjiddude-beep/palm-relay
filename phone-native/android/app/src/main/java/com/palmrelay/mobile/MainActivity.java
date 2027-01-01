package com.palmrelay.mobile;

import android.app.*;
import android.content.*;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.net.URI;

/** Simple owner-facing dashboard. The cloud endpoint and device secret are never editable here. */
public class MainActivity extends Activity {
    private static final int BG=0xfff3f5f9, WHITE=0xffffffff, INK=0xff142337, MUTED=0xff526276,
        BLUE=0xff2155d6, PALE=0xffe8eefc, BORDER=0xffdce3ed, GREEN=0xff166847;
    TextView status, heading, detail, requestTitle, request, controlDetail;
    Button primary, copyAgain, approve, decline, selectApp, disableControl, settings, mode;
    LinearLayout requestCard, controlCard, requestActions;
    Pairing pairing;
    LinearLayout updateCard; TextView updateLabel;
    SelfUpdate availableUpdate; boolean checkingUpdate; long lastUpdateCheck;
    JSONObject shown;
    boolean resumed,busy,hasCode,starting,connectedBefore;
    final Handler handler=new Handler(Looper.getMainLooper());
    private int dp(float n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private GradientDrawable shape(int color,int radius,int stroke){
        GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(radius));if(stroke!=0)d.setStroke(dp(1),stroke);return d;
    }
    private void gap(LinearLayout root,int h){View v=new View(this);root.addView(v,new LinearLayout.LayoutParams(1,dp(h)));}
    private LinearLayout vertical(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);return l;}
    private LinearLayout card(LinearLayout root){
        LinearLayout l=vertical();l.setPadding(dp(20),dp(20),dp(20),dp(20));l.setBackground(shape(WHITE,22,BORDER));
        root.addView(l,new LinearLayout.LayoutParams(-1,-2));return l;
    }
    private TextView label(LinearLayout root,String value,int size,int color,boolean bold){
        TextView t=new TextView(this);t.setText(value);t.setTextSize(size);t.setTextColor(color);
        t.setLineSpacing(dp(2),1.02f);if(bold)t.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        root.addView(t,new LinearLayout.LayoutParams(-1,-2));return t;
    }
    private Button makeButton(String value,boolean solid){
        Button b=new Button(this);b.setText(value);b.setTextSize(16);b.setAllCaps(false);
        b.setTypeface(Typeface.DEFAULT,Typeface.BOLD);b.setTextColor(solid?WHITE:BLUE);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(solid?0x33ffffff:0x222155d6),shape(solid?BLUE:PALE,13,0),null));
        b.setPadding(dp(14),dp(10),dp(14),dp(10));b.setMinHeight(dp(52));b.setMinimumHeight(dp(52));
        b.setStateListAnimator(null);b.setFilterTouchesWhenObscured(true);return b;
    }
    private Button button(LinearLayout root,String value,boolean solid){
        Button b=makeButton(value,solid);root.addView(b,new LinearLayout.LayoutParams(-1,-2));return b;
    }
    private void show(View v,boolean yes){v.setVisibility(yes?View.VISIBLE:View.GONE);}
    private void setText(TextView view,String newText){if(!newText.contentEquals(view.getText()))view.setText(newText);}
    private String cloud(){return getString(R.string.default_relay);}
    private boolean savedKey(){
        try{return pairing.read(cloud()).matches("[A-Za-z0-9_-]{43}");}catch(Exception e){return false;}
    }
    @Override public void onCreate(Bundle b){
        super.onCreate(b);pairing=new Pairing(this);hasCode=savedKey();
        connectedBefore=getPreferences(MODE_PRIVATE).getBoolean("connected_before",false)&&hasCode;
        getWindow().setStatusBarColor(BG);getWindow().setNavigationBarColor(BG);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);scroll.setBackgroundColor(BG);
        LinearLayout root=vertical();root.setPadding(dp(20),dp(20),dp(20),dp(24));scroll.addView(root);setContentView(scroll);
        LinearLayout header=new LinearLayout(this);header.setGravity(Gravity.CENTER_VERTICAL);root.addView(header,new LinearLayout.LayoutParams(-1,-2));
        TextView brand=new TextView(this);brand.setText("Palm Relay");brand.setTextSize(27);brand.setTextColor(INK);brand.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        header.addView(brand,new LinearLayout.LayoutParams(0,-2,1));
        settings=makeButton("Settings",false);header.addView(settings,new LinearLayout.LayoutParams(-2,-2));
        settings.setOnClickListener(v->openSettings());
        gap(root,24);

        LinearLayout main=card(root);
        status=new TextView(this);status.setTextSize(13);status.setTypeface(Typeface.DEFAULT,Typeface.BOLD);status.setPadding(dp(12),dp(7),dp(12),dp(7));
        main.addView(status,new LinearLayout.LayoutParams(-2,-2));
        gap(main,16);heading=label(main,"Connect your phone",25,INK,true);
        gap(main,8);detail=label(main,"Pair once to let your AI request actions.",15,MUTED,false);
        gap(main,20);primary=button(main,"Pair phone",true);primary.setOnClickListener(v->mainAction());
        copyAgain=button(main,"Copy pairing code again",false);((LinearLayout.LayoutParams)copyAgain.getLayoutParams()).topMargin=dp(10);copyAgain.setOnClickListener(v->createPairing());show(copyAgain,false);
        mode=button(main,"Mode: Approve",false);((LinearLayout.LayoutParams)mode.getLayoutParams()).topMargin=dp(10);
        mode.setOnClickListener(v->chooseMode());show(mode,false);

        gap(root,14);
        requestCard=card(root);requestTitle=label(requestCard,"Request to review",20,INK,true);gap(requestCard,8);
        request=label(requestCard,"",15,INK,false);request.setTextIsSelectable(true);
        gap(requestCard,14);requestActions=new LinearLayout(this);requestCard.addView(requestActions);
        decline=makeButton("Decline",false);approve=makeButton("Approve",true);
        LinearLayout.LayoutParams left=new LinearLayout.LayoutParams(0,-2,1);left.rightMargin=dp(8);
        requestActions.addView(decline,left);requestActions.addView(approve,new LinearLayout.LayoutParams(0,-2,1));
        approve.setOnClickListener(v->decide(true));decline.setOnClickListener(v->decide(false));show(requestCard,false);

        controlCard=card(root);((LinearLayout.LayoutParams)controlCard.getLayoutParams()).topMargin=dp(10);label(controlCard,"Screen access",20,INK,true);gap(controlCard,6);
        controlDetail=label(controlCard,"",15,MUTED,false);gap(controlCard,12);
        selectApp=button(controlCard,"Enable screen access",false);selectApp.setOnClickListener(v->enableControl());
        disableControl=button(controlCard,"Stop app control",false);((LinearLayout.LayoutParams)disableControl.getLayoutParams()).topMargin=dp(10);
        disableControl.setOnClickListener(v->{AppControlService ac=AppControlService.instance;if(ac!=null){if("Background".equals(ac.armedPackage())&&RelayService.current!=null)RelayService.current.halt();else ac.disarm();}});show(controlCard,false);
        updateCard=card(root);((LinearLayout.LayoutParams)updateCard.getLayoutParams()).topMargin=dp(10);
        updateLabel=label(updateCard,"Update available",18,INK,true);gap(updateCard,10);
        Button selfUpdate=button(updateCard,"Update Palm Relay",true);selfUpdate.setOnClickListener(v->openSelfUpdate());
        show(updateCard,false);
        gap(root,18);label(root,"Locking your phone or tapping Stop ends screen control.",13,MUTED,false);
        updateUi();
        if(hasCode&&RelayService.current==null&&getSharedPreferences("availability",MODE_PRIVATE).getBoolean("enabled",false))
            handler.post(()->{if(resumed&&RelayService.current==null&&!starting)mainAction();});
    }
    private void mainAction(){
        RelayService s=RelayService.current;
        if(starting)return;
        if(s!=null){s.halt();updateUi();return;}
        if(!hasCode){createPairing();return;}
        try{
            String e=cloud(),t=pairing.read(e);
            if(!t.matches("[A-Za-z0-9_-]{43}"))throw new Exception();
            starting=true;getSharedPreferences("availability",MODE_PRIVATE).edit().putBoolean("enabled",true).apply();updateUi();
            startForegroundService(new Intent(this,RelayService.class).putExtra("endpoint",e).putExtra("token",t));
            handler.postDelayed(()->{starting=false;updateUi();},4000);
        }catch(Exception e){starting=false;toast("Could not connect. Copy your pairing code or reset pairing in Settings.");updateUi();}
    }
    private void createPairing(){
        if(RelayService.current!=null||starting)return;
        try{
            String e=cloud();URI u=new URI(e);
            if(!"https".equals(u.getScheme())||u.getHost()==null||u.getUserInfo()!=null||u.getQuery()!=null||u.getFragment()!=null||!u.getPath().equals("/functions/v1/palm-relay"))throw new Exception();
            String t=pairing.read(e);
            if(t.isEmpty()){
                byte[] random=new byte[32];new java.security.SecureRandom().nextBytes(random);
                t=android.util.Base64.encodeToString(random,android.util.Base64.URL_SAFE|android.util.Base64.NO_WRAP|android.util.Base64.NO_PADDING);
                pairing.save(e,t);
            }
            byte[] hash=java.security.MessageDigest.getInstance("SHA-256").digest(t.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder hex=new StringBuilder();for(byte x:hash)hex.append(String.format(java.util.Locale.US,"%02x",x&255));
            String code=hex.toString();
            // Only the public fingerprint is exposed, never the encrypted device secret.
            hasCode=true;updateUi();
            new AlertDialog.Builder(this).setTitle("One-time pairing").setMessage("Copy this code into your Palm Relay ChatGPT conversation. If replacing an existing install, ask to preserve your AI connectors. Then come back and tap Connect.\n\n"+code)
                .setPositiveButton("Copy code",(d,w)->{getSystemService(android.content.ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Palm Relay pairing fingerprint",code));toast("Code copied. Paste it into ChatGPT.");})
                .setNegativeButton("Close",null).show();
        }catch(Exception e){toast("Could not create a pairing code. Reset pairing in Settings and try again.");}
    }
    private void chooseMode(){
        AppControlService ac=AppControlService.instance;
        if(ac==null){enableControl();return;}
        if(ac.autoModeActive()){
            ac.disarm();updateUi();toast("Approve Mode restored");return;
        }
        new AlertDialog.Builder(this).setTitle("Auto Mode")
          .setMessage("Allow your next explicitly requested task from a paired AI without a separate access popup. Start the task within five minutes. Routine navigation and downloads are included; protected and Android confirmation screens still need you. Auto Mode ends with the task, on lock, disconnect or Stop.")
          .setPositiveButton("Enable Auto Mode",(d,w)->{
              if(ac.armAutoMode()){updateUi();toast("Auto Mode ready for the next task");}
              else toast("Finish any pending request and connect first.");
          }).setNegativeButton("Cancel",null).show();
    }
    private void openSettings(){
        RelayService s=RelayService.current;
        if(s!=null||starting){new AlertDialog.Builder(this).setTitle("Settings").setItems(new String[]{"Check for update","Android permissions"},(d,n)->{if(n==0)checkForUpdate(true);else enableControl();}).setNegativeButton("Close",null).show();return;}
        new AlertDialog.Builder(this).setTitle("Settings").setItems(new String[]{"Copy pairing code","Reset pairing","Android permissions","Check for update"},(d,n)->{
            if(n==0)createPairing();
            else if(n==1)new AlertDialog.Builder(this).setTitle("Reset pairing?").setMessage("This removes the phone’s saved key. You will need to pair again.").setPositiveButton("Reset",(a,w)->{pairing.clear();getSharedPreferences("availability",MODE_PRIVATE).edit().putBoolean("enabled",false).apply();hasCode=false;connectedBefore=false;RelayService.lastMessage="";getPreferences(MODE_PRIVATE).edit().remove("connected_before").apply();updateUi();}).setNegativeButton("Cancel",null).show();
            else if(n==2)enableControl();else checkForUpdate(true);
        }).setNegativeButton("Close",null).show();
    }
    private void enableControl(){
        new AlertDialog.Builder(this).setTitle("Enable AI access").setMessage("Android requires a one-time permission to show access requests and interact with permitted apps. No screen access until you allow a specific AI task. You can stop or revoke access at any time.")
          .setPositiveButton("Open Android settings",(d,w)->startActivity(new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))).setNegativeButton("Not now",null).show();
    }
    private String friendlyAction(String a){
        switch(a){
            case "open_url":return "Open website";
            case "open_app":return "Open app";
            case "share_text":return "Share text";
            case "update_app":return "Update app";
            case "assist_background":return "Background browser request";
            case "background_download":return "Background download request";
            case "assist_phone":
            case "assist_session":return "AI requests access";
            case "screen":return "Share screenshot";
            case "tap":return "Tap";
            case "swipe":return "Swipe";
            case "type_text":return "Type text";
            default:return "Requested action";
        }
    }
    private void updateUi(){
        RelayService s=RelayService.current;boolean active=s!=null;
        if(active)starting=false;
        boolean ready=active&&s.connected;
        if(ready&&!connectedBefore){connectedBefore=true;getPreferences(MODE_PRIVATE).edit().putBoolean("connected_before",true).apply();}
        status.setBackground(shape(ready?0xffdcf5e8:PALE,20,0));status.setTextColor(ready?GREEN:BLUE);
        setText(status,ready?"● Available":active||starting?"● Connecting":"● Disconnected");
        if(ready){
            setText(heading,"Ready for your AI");AppControlService ac=AppControlService.instance;
            boolean auto=ac!=null&&ac.autoModeActive();
            setText(detail,s.backgroundUntil>SystemClock.elapsedRealtime()?"Background Mode is working. Keep using your phone.":auto?"Auto Mode is on. Return to your AI chat.":"Return to your AI chat. Tap Allow when it requests access.");
            setText(mode,s.backgroundUntil>SystemClock.elapsedRealtime()?"Background Mode (tap Stop below)":auto?"Mode: Auto (tap to stop)":"Mode: Approve (tap for Auto)");
            setText(primary,"Go offline");
        }else if(active||starting){
            setText(heading,"Connecting…");setText(detail,"Checking your private connection.");setText(primary,active?"Cancel connection":"Connecting…");
        }else if(!hasCode){
            setText(heading,"Connect your phone");setText(detail,"Pair once, then connect whenever you want AI help.");setText(primary,"Pair phone");
        }else{
            setText(heading,connectedBefore?"Ready to connect":"Finish pairing");
            setText(detail,!RelayService.lastMessage.isEmpty()?RelayService.lastMessage:connectedBefore?"Tap Connect, then return to your AI chat.":"Paste your pairing code into ChatGPT. Once it confirms pairing, tap Connect.");
            setText(primary,"Connect");
        }
        primary.setEnabled(!starting);
        show(mode,ready&&AppControlService.instance!=null);
        mode.setEnabled(!ready||s.backgroundUntil<=SystemClock.elapsedRealtime());
        show(copyAgain,hasCode&&!active&&!starting&&!connectedBefore);
        JSONObject pending=ready?s.task:null;
        boolean invitation=pending!=null&&AppControlService.isInvitation(pending.optString("action"));
        boolean control=pending!=null&&(invitation||AppControlService.isControl(pending.optString("action")));
        shown=control?null:pending;
        show(requestCard,pending!=null&&(!invitation||AppControlService.instance==null));show(requestActions,!control&&pending!=null);
        if(pending!=null){
            setText(requestTitle,friendlyAction(pending.optString("action")));
            setText(request,invitation?"Enable screen access once to receive the approval popup.":control?"Approve from the Palm Relay panel in the app.\n\n"+pending.optString("value"):pending.optString("value"));
        }
        approve.setEnabled(shown!=null&&!busy);decline.setEnabled(shown!=null&&!busy);
        show(controlCard,false);
        if(ready){
            AppControlService ac=AppControlService.instance;
            boolean allowed=ac!=null;String selected=allowed?ac.armedPackage():null;
            show(controlCard,!allowed||selected!=null);
            setText(controlDetail,"Background".equals(selected)?"AI is working in its separate workspace. Your main screen is free.":selected!=null?"AI access is active. Stop at any time.":"Enable once to receive AI access popups.");
            setText(disableControl,"Background".equals(selected)?"Stop background task":"Stop app control");
            show(selectApp,!allowed);show(disableControl,selected!=null);
        }
    }
    final Runnable refresh=new Runnable(){public void run(){updateUi();handler.postDelayed(this,500);}};
    void selectTarget(){
        AppControlService ac=AppControlService.instance;
        if(ac==null||RelayService.current==null)return;
        java.util.List<android.content.pm.ResolveInfo> apps=getPackageManager().queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),0);
        java.util.ArrayList<String> names=new java.util.ArrayList<>(),packages=new java.util.ArrayList<>();
        for(android.content.pm.ResolveInfo ri:apps){
            String pkg=ri.activityInfo.packageName;
            if(!AppControlService.allowedPackage(pkg)||packages.contains(pkg))continue;
            names.add(ri.loadLabel(getPackageManager()).toString());packages.add(pkg);
        }
        new AlertDialog.Builder(this).setTitle("Select one app (5 minutes maximum)").setItems(names.toArray(new String[0]),(d,n)->{
            String pkg=packages.get(n);
            new AlertDialog.Builder(this).setTitle("Allow control of "+names.get(n)+"?").setMessage("App: "+pkg+"\n\nEvery action needs your approval. Access stops after five minutes, on disconnect, or when your screen turns off. Do not choose sensitive apps.").setPositiveButton("Start",(dialog,w)->{
                if(ac.arm(pkg)){Intent launch=getPackageManager().getLaunchIntentForPackage(pkg);if(launch!=null)startActivity(launch);}
            }).setNegativeButton("Cancel",null).show();
        }).setNegativeButton("Cancel",null).show();
    }
    void toast(String s){Toast.makeText(this,s,Toast.LENGTH_LONG).show();}
    void decide(boolean yes){
        RelayService s=RelayService.current;JSONObject selected=shown;
        if(s==null||selected==null||busy||!resumed)return;
        busy=true;
        s.decide(selected,yes,ok->{
            busy=false;
            if(!ok){toast("Request expired or disconnected.");return;}
            if(!yes){toast("Declined");return;}
            boolean launched=false;
            try {
                if(!resumed||!hasWindowFocus()||RelayService.current!=s||getSystemService(KeyguardManager.class).isDeviceLocked()||!getSystemService(PowerManager.class).isInteractive())throw new SecurityException();
                String value=selected.getString("value"),action=selected.getString("action"); Intent i;
                if("open_url".equals(action)){
                    URI u=new URI(value);if(!"https".equals(u.getScheme())||u.getHost()==null||u.getUserInfo()!=null||value.contains("\\"))throw new SecurityException();
                    i=new Intent(Intent.ACTION_VIEW,Uri.parse(value)).addCategory(Intent.CATEGORY_BROWSABLE);
                }else if("open_app".equals(action)){
                    if(!value.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")||value.equals(getPackageName()))throw new SecurityException();
                    i=getPackageManager().getLaunchIntentForPackage(value);if(i==null)throw new Exception();
                } else if("share_text".equals(action)){
                    i=Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,value),"Choose where to share");
                }else if("update_app".equals(action)){
                    i=new Intent(this,UpdateActivity.class).putExtra("update",value);
                }else throw new SecurityException();
                startActivity(i);launched=true;
            }catch(Exception ex){toast("Action was not launched.");}
            s.result(selected.optString("id"),launched);
        });
    }
    private void checkForUpdate(boolean manual){
        long now=SystemClock.elapsedRealtime();
        if(checkingUpdate||(!manual&&lastUpdateCheck!=0&&now-lastUpdateCheck<21600000L))return;
        checkingUpdate=true;
        new Thread(()->{
            SelfUpdate update=null;boolean failed=false;
            try{update=SelfUpdate.check(getApplicationContext());}catch(Exception e){failed=true;}
            final SelfUpdate found=update;final boolean error=failed;
            handler.post(()->{
                if(isFinishing()||isDestroyed())return;
                checkingUpdate=false;
                if(error){if(manual)toast("Could not check for updates. Try again later.");return;}
                lastUpdateCheck=SystemClock.elapsedRealtime();
                availableUpdate=found;show(updateCard,found!=null);
                if(found!=null){setText(updateLabel,"Update available · "+found.versionName);if(manual)openSelfUpdate();}
                else if(manual)toast("Palm Relay is up to date.");
            });
        },"palm-update-check").start();
    }
    private void openSelfUpdate(){
        SelfUpdate update=availableUpdate;if(update==null)return;
        try{startActivity(new Intent(this,UpdateActivity.class).putExtra("update",update.payload())
            .putExtra("self_update",true).putExtra("version_code",update.versionCode)
            .putExtra("version_name",update.versionName));}catch(Exception e){toast("Update unavailable.");}
    }
    protected void onResume(){super.onResume();resumed=true;handler.post(refresh);checkForUpdate(false);}
    protected void onPause(){resumed=false;handler.removeCallbacks(refresh);super.onPause();}
}
