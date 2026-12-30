package com.palmrelay.mobile;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.net.URI;

public class MainActivity extends Activity {
    EditText endpoint, token;
    TextView status, request;
    Button start,approve,decline,stop,forget,pair;
    Pairing pairing;
    JSONObject shown;
    boolean resumed,busy;
    final Handler handler=new Handler(Looper.getMainLooper());
    final Runnable refresh=new Runnable(){public void run(){
        RelayService s=RelayService.current;
        status.setText(s==null?"Disconnected":s.state);
        start.setEnabled(s==null); stop.setEnabled(s!=null); forget.setEnabled(s==null); pair.setEnabled(s==null);
        endpoint.setEnabled(s==null);token.setEnabled(s==null);
        shown=s==null?null:s.task;
        request.setText(shown==null?"No task pending":shown.optString("action")+"\n\n"+shown.optString("value"));
        approve.setEnabled(shown!=null&&!busy);decline.setEnabled(shown!=null&&!busy);
        handler.postDelayed(this,500);
    }};
    private TextView text(LinearLayout root,String t,int size){TextView v=new TextView(this);v.setText(t);v.setTextSize(size);root.addView(v);return v;}
    private Button button(LinearLayout root,String label){Button b=new Button(this);b.setText(label);root.addView(b);return b;}
    public void onCreate(Bundle b){
        super.onCreate(b);pairing=new Pairing(this);
        ScrollView scroll=new ScrollView(this);LinearLayout root=new LinearLayout(this);root.setOrientation(1);
        int p=(int)(24*getResources().getDisplayMetrics().density);root.setPadding(p,p,p,p);scroll.addView(root);setContentView(scroll);
        text(root,"Palm Relay",30);status=text(root,"Disconnected",18);
        text(root,"Pair to your private relay server. Sessions end after 30 minutes or when the screen turns off.",14);
        endpoint=new EditText(this);endpoint.setSingleLine();endpoint.setHint("https://your-relay.example");endpoint.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);endpoint.setText(pairing.endpoint().isEmpty()?getString(R.string.default_relay):pairing.endpoint());root.addView(endpoint);
        token=new EditText(this);token.setHint("Device token (blank uses saved pairing)");token.setSingleLine();token.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);token.setSaveEnabled(false);root.addView(token);
        pair=button(root,"Create pairing code");pair.setOnClickListener(v->createPairing());
        start=button(root,"Start session");stop=button(root,"Disconnect");forget=button(root,"Forget pairing");forget.setOnClickListener(v->{pairing.clear();endpoint.setText("");token.setText("");});text(root,"Review requested action",20);request=text(root,"No task pending",18);
        approve=button(root,"Approve and launch");decline=button(root,"Decline");
        start.setOnClickListener(v->{
            try{
                String e=endpoint.getText().toString().trim().replaceAll("/+$",""),t=token.getText().toString().trim();
                URI u=new URI(e);
                if(t.isEmpty())t=pairing.read(e);
                if(!"https".equals(u.getScheme())||u.getHost()==null||u.getUserInfo()!=null||u.getQuery()!=null||u.getFragment()!=null||!(u.getPath().isEmpty()||u.getPath().equals("/functions/v1/palm-relay"))||!t.matches("[A-Za-z0-9_-]{43,}"))throw new Exception();
                pairing.save(e,t);
                start.setEnabled(false);
                startForegroundService(new Intent(this,RelayService.class).putExtra("endpoint",e).putExtra("token",t));
                token.setText("");
            }catch(Exception ex){toast("Enter the HTTPS relay origin and private token.");}
        });
        stop.setOnClickListener(v->{RelayService s=RelayService.current;if(s!=null)s.halt();});
        approve.setOnClickListener(v->decide(true));decline.setOnClickListener(v->decide(false));
    }
    void createPairing(){
        try {
            String e=endpoint.getText().toString().trim().replaceAll("/+$","");
            URI u=new URI(e);
            if(!"https".equals(u.getScheme())||u.getHost()==null||u.getUserInfo()!=null||u.getQuery()!=null||u.getFragment()!=null||!u.getPath().equals("/functions/v1/palm-relay"))throw new Exception();
            // Never copy or display the actual private token.
            String t=pairing.read(e);
            if(t.isEmpty()){
                byte[] random=new byte[32];new java.security.SecureRandom().nextBytes(random);
                t=android.util.Base64.encodeToString(random,android.util.Base64.URL_SAFE|android.util.Base64.NO_WRAP|android.util.Base64.NO_PADDING);
                pairing.save(e,t);
            }
            byte[] hash=java.security.MessageDigest.getInstance("SHA-256").digest(t.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder hex=new StringBuilder();for(byte x:hash)hex.append(String.format(java.util.Locale.US,"%02x",x&255));
            final String code=hex.toString();
            new AlertDialog.Builder(this).setTitle("Pair this phone").setMessage("Copy this public fingerprint into your Palm Relay chat. The private device key never leaves the phone except over HTTPS to the paired server. Then tap Start session.\n\n"+code)
                .setPositiveButton("Copy pairing code",(d,w)->{getSystemService(android.content.ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Palm Relay pairing fingerprint",code));toast("Pairing code copied");})
                .setNegativeButton("Close",null).show();
        } catch(Exception e){toast("Enter the Palm Relay cloud endpoint first, or forget the old pairing.");}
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
    protected void onResume(){super.onResume();resumed=true;handler.post(refresh);}
    protected void onPause(){resumed=false;handler.removeCallbacks(refresh);super.onPause();}
}
