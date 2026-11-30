package cn.xybcm.eslpanel;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import java.io.*;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity implements BleLink.Listener {
    private static final int PAPER=0xfff3f5ef, CARD=0xfffdfef9, INK=0xff192c23, DIM=0xff53665b,
            LINE=0xffdce4d7, FOREST=0xff17392b, GREEN=0xff24553c, LIME=0xffdaef98,
            SOFT=0xffe8f0e3, WHITE=0xfff7fff1, BAD=0xff9e302a;
    private static final int PERMISSIONS=10, ENABLE_BT=11, PICK=12, ENABLE_LOCATION=13;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final ExecutorService images=Executors.newSingleThreadExecutor();
    private BleLink ble;
    private BleLink.Info info;
    private List<BleLink.Device> devices=new ArrayList<>();
    private String link="未连接", task="", imageName="示例画面";
    private int page, progress=-1, persist, pendingBt, imageGeneration;
    private boolean busy, connecting, scanning, loading, gettingCode, submitting, closed, previewFit;
    private final Runnable scanDone=()->{scanning=false;if(info==null&&!connecting){link=devices.isEmpty()?"未发现设备，可以再扫一次":"扫描结束，选择一台设备连接";render(true);}};
    private long codeStart;
    private short[] pixels, flashPixels;
    private Uri source;
    private Bitmap preview;
    private int bootMs=1500;
    private int[] lights={55,0,0,0};
    private LinearLayout root, body, nav, status, deviceRows;
    private TextView badge, statusText, scanButton, detachButton;
    private ProgressBar bar;
    private ScrollView scroll;
    private AlertDialog codeDialog;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                | (Build.VERSION.SDK_INT>=26 ? View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR : 0));
        if (Build.VERSION.SDK_INT>=29) getWindow().setNavigationBarContrastEnforced(false);
        loadDemo();
        ble=new BleLink(this,this);
        buildShell(); showPage(0);
    }

    private int dp(float v){return Math.round(getResources().getDisplayMetrics().density*v);}
    private LinearLayout col(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);return l;}
    private LinearLayout row(){LinearLayout l=new LinearLayout(this);l.setGravity(Gravity.CENTER_VERTICAL);return l;}
    private LinearLayout.LayoutParams lp(int w,int h){return new LinearLayout.LayoutParams(w,h);}
    private void pad(View v,int a,int b,int c,int d){v.setPadding(dp(a),dp(b),dp(c),dp(d));}
    private void space(LinearLayout l,int d){l.addView(new View(this),lp(1,dp(d)));}
    private void gap(LinearLayout l,int d){l.addView(new View(this),lp(dp(d),1));}
    private TextView text(String s,int size,int color,boolean bold){
        TextView t=new TextView(this);t.setText(s);t.setTextSize(size);t.setTextColor(color);
        if(bold)t.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        return t;
    }
    private TextView micro(String s,int color){TextView t=text(s,11,color,true);t.setLetterSpacing(.14f);return t;}
    private GradientDrawable round(int color,int radius,int border){
        GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(radius));
        if(border!=0)d.setStroke(dp(1),border);return d;
    }
    private TextView pill(String label,int fill,int color){
        TextView v=text(label,12,color,true);v.setGravity(Gravity.CENTER);pad(v,12,5,12,5);v.setBackground(round(fill,18,0));return v;
    }
    private TextView button(String label,boolean main, boolean enabled,Runnable action){
        TextView v=text(label,14,main?Color.WHITE:GREEN,true);styleButton(v,main);v.setGravity(Gravity.CENTER);
        v.setMinHeight(dp(48));pad(v,12,6,12,6);v.setFocusable(true);v.setOnClickListener(w->action.run());
        enable(v,enabled);return v;
    }
    private void styleButton(TextView v,boolean main){
        v.setTextColor(main?Color.WHITE:GREEN);
        v.setBackground(new RippleDrawable(ColorStateList.valueOf(0x25296843),round(main?GREEN:SOFT,16,0),round(Color.WHITE,16,0)));
    }
    private void enable(View v,boolean on){if(v!=null){v.setEnabled(on);v.setAlpha(on?1:.46f);}}
    private void wide(LinearLayout l,View v){l.addView(v,lp(-1,-2));}
    private void share(LinearLayout l,View v){l.addView(v,new LinearLayout.LayoutParams(0,-2,1));}
    private LinearLayout card(LinearLayout parent){
        LinearLayout c=col();pad(c,16,15,16,15);c.setBackground(round(CARD,22,LINE));wide(parent,c);return c;
    }
    private void copy(LinearLayout l,String s){TextView v=text(s,13,DIM,false);v.setLineSpacing(dp(3),1);wide(l,v);}
    private void heading(LinearLayout l,String label,String title,String sub){
        wide(l,micro(label,GREEN));space(l,3);wide(l,text(title,29,INK,true));space(l,4);copy(l,sub);space(l,17);
    }
    private void cardHeading(LinearLayout l,String title,String sub){
        wide(l,text(title,17,INK,true));if(!sub.isEmpty()){space(l,4);copy(l,sub);}space(l,11);
    }

    private void buildShell(){
        root=col();root.setBackgroundColor(PAPER);setContentView(root);
        root.setOnApplyWindowInsetsListener((v,i)->{
            if(Build.VERSION.SDK_INT>=30){
                android.graphics.Insets x=i.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
                root.setPadding(x.left,x.top,x.right,x.bottom);
            }
            return i;
        });
        if(Build.VERSION.SDK_INT>=35)root.requestApplyInsets();
        else root.setOnApplyWindowInsetsListener(null);
        LinearLayout header=row();pad(header,18,8,18,9);wide(root,header);
        ImageView logo=new ImageView(this);logo.setImageResource(R.drawable.ic_panel);logo.setBackground(round(FOREST,13,0));logo.setClipToOutline(true);
        header.addView(logo,lp(dp(42),dp(42)));gap(header,10);
        LinearLayout word=col();header.addView(word,new LinearLayout.LayoutParams(0,-2,1));
        wide(word,text("ESL Panel",19,INK,true));wide(word,micro("DISPLAY STUDIO",DIM));
        badge=pill("未连接",SOFT,DIM);header.addView(badge,lp(-2,-2));
        status=col();pad(status,20,3,20,4);wide(root,status);
        statusText=text("",12,GREEN,false);wide(status,statusText);
        bar=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);bar.setMax(100);
        bar.setProgressTintList(ColorStateList.valueOf(GREEN));status.addView(bar,lp(-1,dp(8)));
        status.setVisibility(View.GONE);
        scroll=new ScrollView(this);scroll.setClipToPadding(false);scroll.setFillViewport(true);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        body=col();pad(body,18,10,18,20);scroll.addView(body,new ScrollView.LayoutParams(-1,-2));
        nav=row();pad(nav,14,5,14,7);wide(root,nav);updateTabs();
    }
    private void updateTabs(){
        nav.removeAllViews();String[] captions={"连接","画面","设备"};
        for(int n=0;n<3;n++){
            final int p=n;LinearLayout item=col();item.setGravity(Gravity.CENTER);pad(item,2,6,2,5);
            item.setMinimumHeight(dp(57));item.setBackground(new RippleDrawable(ColorStateList.valueOf(0x24296843),round(page==p?SOFT:PAPER,16,0),round(Color.WHITE,16,0)));
            View glyph=new NavIcon(p,page==p?GREEN:DIM);item.addView(glyph,lp(dp(23),dp(23)));
            TextView label=text(captions[n],12,page==p?GREEN:DIM,page==p);label.setGravity(Gravity.CENTER);wide(item,label);
            item.setContentDescription(captions[n]);item.setSelected(page==p);item.setFocusable(true);item.setOnClickListener(v->showPage(p));
            share(nav,item);if(n<2)gap(nav,6);
        }
    }
    private final class NavIcon extends View{
        final int type,color;final Paint ink=new Paint(3);
        NavIcon(int t,int c){super(MainActivity.this);type=t;color=c;}
        @Override protected void onDraw(Canvas canvas){
            canvas.save();canvas.scale(getWidth()/24f,getHeight()/24f);
            ink.setColor(color);ink.setStyle(Paint.Style.STROKE);ink.setStrokeWidth(1.7f);ink.setStrokeCap(Paint.Cap.ROUND);ink.setStrokeJoin(Paint.Join.ROUND);
            if(type==0){canvas.drawLine(12,3,12,21,ink);Path p=new Path();p.moveTo(7,7);p.lineTo(16,16);p.lineTo(12,21);p.moveTo(7,17);p.lineTo(16,8);p.lineTo(12,3);canvas.drawPath(p,ink);}
            else if(type==1){canvas.drawRoundRect(3,5,21,19,3,3,ink);canvas.drawCircle(15.5f,9.5f,1.6f,ink);Path p=new Path();p.moveTo(4,16);p.lineTo(9,11);p.lineTo(14,17);p.lineTo(17,14);p.lineTo(20,17);canvas.drawPath(p,ink);}
            else{canvas.drawLine(5,4,5,20,ink);canvas.drawLine(12,4,12,20,ink);canvas.drawLine(19,4,19,20,ink);ink.setStyle(Paint.Style.FILL);canvas.drawCircle(5,9,2.7f,ink);canvas.drawCircle(12,15,2.7f,ink);canvas.drawCircle(19,8,2.7f,ink);}
            canvas.restore();
        }
    }
    private void showPage(int p){page=p;updateTabs();render(false);}
    private void render(boolean preserve){
        int y=preserve?scroll.getScrollY():0;
        body.removeAllViews();deviceRows=null;scanButton=null;detachButton=null;
        badge.setText(info!=null?"● 已连接":connecting?"连接中":scanning?"扫描中":"未连接");
        badge.setTextColor(info!=null?FOREST:DIM);badge.setBackground(round(info!=null?LIME:SOFT,18,0));
        if(page==0)connectionPage();else if(page==1)canvasPage();else controlsPage();
        scroll.post(()->scroll.scrollTo(0,y));
    }
    private boolean idle(){return info!=null&&!busy&&persist==0;}
    private void connectionPage(){
        LinearLayout hero=col();hero.setBackground(round(FOREST,25,0));pad(hero,18,17,18,18);wide(body,hero);
        LinearLayout top=row();wide(hero,top);share(top,micro("01  /  CONNECTION",LIME));top.addView(pill("BLE",0xff2d5141,WHITE));
        space(hero,10);wide(hero,text("连接副屏",30,WHITE,true));space(hero,5);
        TextView hs=text(info==null?"等待板子完成开机，然后扫描附近设备。":info.name+"  ·  "+info.boardId,13,0xffd1e4d4,false);
        wide(hero,hs);space(hero,12);
        LinearLayout tags=row();wide(hero,tags);tags.addView(pill("320 × 240",0xff2d5141,WHITE));gap(tags,7);
        tags.addView(pill(info==null?"DA14585":info.valueLimit+" B / 包",0xff2d5141,WHITE));
        if(info!=null){space(hero,6);wide(hero,text(info.indexed4?"在线能力：原色 · 四色":info.rectangles?"在线能力：原色矩形":"在线能力：16×16 图块",12,0xffd1e4d4,false));}
        space(body,14);LinearLayout c=card(body);cardHeading(c,"附近设备",link);
        LinearLayout actions=row();wide(c,actions);
        scanButton=button(scanning?"扫描中…":"扫描设备",true,!busy&&!connecting&&!scanning&&info==null,()->withBluetooth(1));share(actions,scanButton);gap(actions,8);
        detachButton=button(info!=null?"断开连接":"停止",false,scanning||connecting||info!=null,this::stopLink);share(actions,detachButton);
        space(c,11);deviceRows=col();wide(c,deviceRows);deviceList();
        space(body,13);copy(body,"扫描只显示广播目标服务的设备。连接后以板 ID 识别设备，不用在系统设置里提前配对。");
    }
    private void deviceList(){
        if(deviceRows==null)return;deviceRows.removeAllViews();
        if(devices.isEmpty()){copy(deviceRows,"还没有发现设备");return;}
        for(BleLink.Device d:devices){
            LinearLayout entry=row();pad(entry,10,9,10,9);entry.setBackground(round(PAPER,13,0));wide(deviceRows,entry);
            LinearLayout details=col();share(entry,details);wide(details,text(d.name,14,INK,true));
            wide(details,text(d.address+"  ·  "+d.rssi+" dBm",11,DIM,false));gap(entry,4);
            entry.addView(button("连接",false,info==null&&!busy&&!connecting,()->connect(d)),lp(-2,-2));space(deviceRows,5);
        }
    }
    private void canvasPage(){
        heading(body,"02  /  CANVAS","画面工作室","预览、投送，或保存到副屏的离线底图槽。");
        LinearLayout c=card(body);LinearLayout top=row();wide(c,top);TextView n=text(imageName,16,INK,true);
        n.setMaxLines(1);n.setEllipsize(TextUtils.TruncateAt.END);share(top,n);gap(top,6);top.addView(pill("320 × 240",SOFT,GREEN));space(c,10);
        ImageView image=new ImageView(this){@Override protected void onMeasure(int w,int h){int width=View.MeasureSpec.getSize(w);super.onMeasure(w,View.MeasureSpec.makeMeasureSpec(width*3/4,View.MeasureSpec.EXACTLY));}};
        image.setImageBitmap(preview);image.setScaleType(ImageView.ScaleType.FIT_CENTER);image.setBackground(round(FOREST,13,0));image.setClipToOutline(true);
        image.setContentDescription("原色画面预览");wide(c,image);space(c,8);copy(c,loading?"正在处理图片…":"原色预览 · 四色模式会按条带量化颜色");space(c,10);
        LinearLayout inputs=row();wide(c,inputs);share(inputs,button("选择图片",false,!busy&&persist==0,this::pickImage));gap(inputs,7);
        share(inputs,button("示例画面",false,!busy&&persist==0,()->{loadDemo();render(true);}));
        if(source!=null){space(c,6);wide(c,button(previewFit?"适应留边 · 切换为填满":"填满裁切 · 切换为适应",false,!loading&&!busy&&persist==0,()->{previewFit=!previewFit;decode(source,imageName); }));}
        space(body,12);LinearLayout send=card(body);cardHeading(send,"在线投送","只更新当前画面，不写 Flash。在线条带逐块刷新。");
        LinearLayout actions=row();wide(send,actions);boolean ready=idle()&&!loading&&pixels!=null;
        share(actions,button("投送原色",true,ready,()->startTask("准备投送原色…",()->ble.sendImage(pixels,false))));gap(actions,8);
        share(actions,button("投送四色",false,ready&&info.indexed4,()->startTask("准备投送四色…",()->ble.sendImage(pixels,true))));
        if(info!=null&&!info.indexed4){space(send,6);copy(send,"当前固件未报告四色能力。");}
        space(body,12);LinearLayout off=card(body);cardHeading(off,"离线底图","重启后仍可显示。单槽写入会替换现有底图，需屏显验证码。");
        wide(off,button("写入离线底图",false,ready,()->new AlertDialog.Builder(this).setTitle("覆盖现有离线底图？")
                .setMessage("开始擦除后旧图不可恢复。请确认供电稳定并保持手机靠近副屏；中途断开可能只剩测试图。")
                .setNegativeButton("取消",null).setPositiveButton("继续授权",(d,w)->{flashPixels=pixels;requestCode(1);}).show()));
    }
    private void controlsPage(){
        heading(body,"03  /  HARDWARE","设备控制","调整灯光和开机行为，不影响保存在手机上的图片。");
        LinearLayout c=card(body);cardHeading(c,"灯光调节","滑动后点应用；背光 70–100 为同一实际亮度档。");
        slider(c,"屏幕背光",0,GREEN);slider(c,"红色通道",1,0xffaa453b);slider(c,"绿色通道",2,0xff366e44);slider(c,"蓝色通道",3,0xff3b6599);
        space(c,7);wide(c,button("应用灯光",true,idle(),()->startTask("正在应用灯光…",()->ble.updateLights(lights[0],lights[1],lights[2],lights[3]))));
        space(body,12);LinearLayout d=card(body);cardHeading(d,"开机介绍图","设置停留时间（0–10000 ms），0 跳过。需授权，重启生效，固件不支持回读现值。");
        LinearLayout timer=row();wide(d,timer);EditText time=field(Integer.toString(bootMs),5);time.setHint("1500");time.setContentDescription("停留时间，毫秒");
        share(timer,time);gap(timer,8);timer.addView(text("ms",14,DIM,true));gap(timer,12);
        timer.addView(button("保存时长",false,idle(),()->{
            try{int v=Integer.parseInt(time.getText().toString());if(v<0||v>10000)throw new NumberFormatException();bootMs=v;}
            catch(NumberFormatException e){time.setError("请输入 0–10000");return;}
            ((InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(time.getWindowToken(),0);
            requestCode(2);
        }));space(body,12);LinearLayout e=card(body);cardHeading(e,"清空当前画面","填黑屏幕，不会删除 Flash 中的离线底图。");
        wide(e,button("清屏",false,idle(),()->new AlertDialog.Builder(this).setTitle("清空当前画面？")
                .setNegativeButton("取消",null).setPositiveButton("清屏",(a,b)->startTask("正在清屏…",()->ble.clear())).show()));
    }
    private EditText field(String value,int max){
        EditText f=new EditText(this);f.setSingleLine();f.setTextSize(16);f.setTextColor(INK);f.setInputType(InputType.TYPE_CLASS_NUMBER);
        f.setFilters(new InputFilter[]{new InputFilter.LengthFilter(max)});f.setText(value);f.setMinHeight(dp(48));pad(f,14,4,14,4);f.setBackground(round(PAPER,13,LINE));return f;
    }
    private void slider(LinearLayout l,String name,int idx,int tint){
        LinearLayout labels=row();wide(l,labels);share(labels,text(name,13,INK,true));TextView value=text(lights[idx]+"%",13,tint,true);labels.addView(value);
        SeekBar seek=new SeekBar(this);seek.setContentDescription(name);seek.setMax(100);seek.setProgress(lights[idx]);
        seek.setProgressTintList(ColorStateList.valueOf(tint));seek.setThumbTintList(ColorStateList.valueOf(tint));
        l.addView(seek, lp(-1, dp(40)));
        seek.setEnabled(idle());
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar v,int p,boolean user){if(user){lights[idx]=p;value.setText(p+"%");}}
            public void onStartTrackingTouch(SeekBar v){} public void onStopTrackingTouch(SeekBar v){}
        });
    }

    private String[] bluetoothPermissions(){return Build.VERSION.SDK_INT>=31?new String[]{Manifest.permission.BLUETOOTH_SCAN,Manifest.permission.BLUETOOTH_CONNECT}:new String[]{Manifest.permission.ACCESS_FINE_LOCATION};}
    private void withBluetooth(int action){
        pendingBt=action;String[] perms=bluetoothPermissions();for(String p:perms)if(checkSelfPermission(p)!=PackageManager.PERMISSION_GRANTED){requestPermissions(perms,PERMISSIONS);return;}
        BluetoothManager manager=(BluetoothManager)getSystemService(BLUETOOTH_SERVICE);
        BluetoothAdapter adapter=manager==null?null:manager.getAdapter();
        if(adapter==null){onError("此设备不支持蓝牙");return;}
        if(!adapter.isEnabled()){try{startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE),ENABLE_BT);}catch(Exception e){onError("请在系统设置中打开蓝牙");}return;}
        if (Build.VERSION.SDK_INT < 31 && !isSystemLocationEnabled()) {
            onError("系统定位已关闭");
            new AlertDialog.Builder(this)
                    .setTitle("打开系统定位")
                    .setMessage("位置权限已授权。此 Android 版本扫描蓝牙还需要打开系统定位开关。开启后返回即可继续扫描。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("打开定位设置", (dialog, which) -> {
                        try {
                            startActivityForResult(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS), ENABLE_LOCATION);
                        } catch (android.content.ActivityNotFoundException e) {
                            onError("请在手机设置中打开系统定位，再重新扫描");
                        }
                    }).show();
            return;
        }
        if(action==1){scanning=true;link="正在扫描附近副屏（15 秒）";task="";refreshStatus();render(true);
            ui.removeCallbacks(scanDone);ui.postDelayed(scanDone,15_000);ble.scan();}
    }
    private boolean isSystemLocationEnabled() {
        LocationManager manager = (LocationManager) getSystemService(LOCATION_SERVICE);
        if (manager == null) return false;
        if (Build.VERSION.SDK_INT >= 28) return manager.isLocationEnabled();
        return manager.isProviderEnabled(LocationManager.GPS_PROVIDER)
                || manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER);
    }
    @Override public void onRequestPermissionsResult(int request,String[] perms,int[] grants){
        super.onRequestPermissionsResult(request,perms,grants);if(request!=PERMISSIONS)return;
        for(int g:grants)if(g!=PackageManager.PERMISSION_GRANTED){
            onError(Build.VERSION.SDK_INT >= 31 ? "请授予附近设备权限" : "请授予位置权限以扫描蓝牙设备");
            return;
        }
        if(grants.length>0)withBluetooth(pendingBt);
    }
    private void connect(BleLink.Device d){
        if(info!=null||busy||connecting)return;
        scanning=false;ui.removeCallbacks(scanDone);connecting=true;link="正在连接…";task="";refreshStatus();render(true);ble.connect(d);
    }
    private void stopLink(){
        if(submitting){new AlertDialog.Builder(this).setTitle("中止并断开？").setMessage("如果正在擦写离线底图，中止可能导致旧图丢失。")
                .setNegativeButton("继续等待",null).setPositiveButton("中止",(d,w)->endLink()).show();return;}
        endLink();
    }
    private void endLink(){scanning=false;connecting=false;ui.removeCallbacks(scanDone);resetPersist();ble.stopScan();ble.disconnect();}
    private void startTask(String label,Runnable r){
        if(!idle())return;busy=true;progress=0;task=label;refreshStatus();render(true);r.run();
    }
    private void requestCode(int mode){
        if(!idle())return;persist=mode;gettingCode=true;codeStart=SystemClock.elapsedRealtime();busy=true;progress=0;task="正在请求副屏显示验证码…";
        refreshStatus();render(true);ble.requestCode();
    }
    private void showCode(){
        if(codeDialog!=null||persist==0||closed||info==null)return;
        LinearLayout layout=col();pad(layout,22,3,22,6);
        copy(layout,"请查看板子屏幕，并在 90 秒内输入四位码。板 ID："+info.boardId);space(layout,10);
        EditText edit=field("",4);edit.setHint("0000");edit.setContentDescription("四位屏显验证码");wide(layout,edit);
        codeDialog=new AlertDialog.Builder(this).setTitle(persist==1?"授权写入底图":"授权保存时长").setView(layout)
                .setNegativeButton("取消",(d,w)->endLink()).setPositiveButton("验证并写入",null).create();
        codeDialog.setOnCancelListener(d->endLink());codeDialog.show();
        codeDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String code=edit.getText().toString();if(!code.matches("[0-9]{4}")){edit.setError("请输入四位数字");return;}
            codeDialog.dismiss();codeDialog=null;submitting=true;busy=true;progress=0;task="正在验证屏显码…";refreshStatus();render(true);
            if(persist==1)ble.uploadOffline(code,flashPixels);else ble.setBootTime(code,bootMs);
        });
        ui.postDelayed(()->{if(codeDialog!=null&&!submitting&&SystemClock.elapsedRealtime()-codeStart>=90_000){endLink();onError("已超过验证码等待时间，请重新连接");}},90_000);
    }
    private void resetPersist(){persist=0;gettingCode=false;submitting=false;flashPixels=null;if(codeDialog!=null){codeDialog.dismiss();codeDialog=null;}}
    private void refreshStatus(){
        status.setVisibility(task.isEmpty()?View.GONE:View.VISIBLE);statusText.setText(task+(busy&&progress>=0?"   ·   "+progress+"%":""));
        bar.setVisibility(busy&&progress>=0?View.VISIBLE:View.GONE);bar.setProgress(Math.max(0,progress));
        if(busy||persist!=0)getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }
    @Override public void onDevices(List<BleLink.Device> list){if(closed)return;devices=new ArrayList<>(list);deviceList();}
    @Override public void onLink(String state,BleLink.Info value){
        if(closed)return;boolean becameReady=info==null&&value!=null;boolean wasReady=info!=null;info=value;link=state;
        connecting=value==null&&"正在连接".equals(state);
        if(becameReady&&value.lights!=null)lights=value.lights.clone();
        if(value==null&&wasReady){resetPersist();busy=false;progress=-1;}
        refreshStatus();render(true);
    }
    @Override public void onTask(String message,int value){
        if(closed)return;boolean old=busy;busy=value>=0;progress=value;task=message;refreshStatus();if(old!=busy)render(true);
        if(value<0&&gettingCode&&info!=null){gettingCode=false;showCode();}
    }
    @Override public void onError(String message){
        if(closed)return;if(scanning){scanning=false;ui.removeCallbacks(scanDone);link="扫描未完成";}
        busy=false;progress=-1;task=message;resetPersist();refreshStatus();render(true);
    }

    private void pickImage(){
        Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT);intent.addCategory(Intent.CATEGORY_OPENABLE);intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES,new String[]{"image/*","application/octet-stream"});
        try{startActivityForResult(intent,PICK);}catch(Exception e){onError("找不到系统文件选择器");}
    }
    @Override protected void onActivityResult(int req,int result,Intent data){
        super.onActivityResult(req,result,data);
        if(req==ENABLE_BT&&result==RESULT_OK)withBluetooth(pendingBt);
        // 系统定位设置通常返回 RESULT_CANCELED，即使开关已打开。
        if (req == ENABLE_LOCATION && isSystemLocationEnabled()) withBluetooth(1);
        if(req==PICK&&result==RESULT_OK&&data!=null&&data.getData()!=null){Uri uri=data.getData();previewFit=false;decode(uri,filename(uri));}
    }
    private String filename(Uri uri){
        try(Cursor c=getContentResolver().query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){
            if(c!=null&&c.moveToFirst()&&c.getString(0)!=null)return c.getString(0);
        }catch(Exception ignored){}return "导入图片";
    }
    private void decode(Uri uri,String name){
        final int gen=++imageGeneration;final boolean fit=previewFit;loading=true;render(true);
        images.submit(()->{
            try{
                short[] data=name.toLowerCase(java.util.Locale.ROOT).endsWith(".rgb565")?readRaw(uri):readPicture(uri,fit);
                ui.post(()->{if(closed||gen!=imageGeneration)return;loading=false;source=uri;imageName=name;setPixels(data);render(true);});
            }catch(Exception|OutOfMemoryError e){ui.post(()->{if(closed||gen!=imageGeneration)return;loading=false;render(true);
                new AlertDialog.Builder(this).setTitle("无法读取图片").setMessage(e.getMessage()!=null?e.getMessage():"图片太大或格式不支持").setPositiveButton("知道了",null).show();});}
        });
    }
    private short[] readRaw(Uri uri) throws IOException{
        short[] data=new short[320*240];try(DataInputStream in=new DataInputStream(new BufferedInputStream(getContentResolver().openInputStream(uri)))){
            for(int i=0;i<data.length;i++){try{data[i]=in.readShort();}catch(EOFException e){throw new IOException("RGB565 文件应为 153600 字节，无文件头");}}
            if(in.read()!=-1)throw new IOException("RGB565 文件应为 153600 字节，无文件头");
        }return data;
    }
    private short[] readPicture(Uri uri,boolean fit) throws IOException{
        Bitmap input;
        if(Build.VERSION.SDK_INT>=28){
            input=ImageDecoder.decodeBitmap(ImageDecoder.createSource(getContentResolver(),uri),(decoder,header,src)->{
                int w=header.getSize().getWidth(),h=header.getSize().getHeight();double scale=Math.min(1,Math.min(1280.0/w,1280.0/h));
                decoder.setTargetSize(Math.max(1,(int)(w*scale)),Math.max(1,(int)(h*scale)));decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            });
        }else{
            BitmapFactory.Options options=new BitmapFactory.Options();options.inJustDecodeBounds=true;
            try(InputStream in=getContentResolver().openInputStream(uri)){BitmapFactory.decodeStream(in,null,options);}
            options.inJustDecodeBounds=false;options.inSampleSize=1;
            while(Math.max(options.outWidth,options.outHeight)/options.inSampleSize>1280)options.inSampleSize*=2;
            try(InputStream in=getContentResolver().openInputStream(uri)){input=BitmapFactory.decodeStream(in,null,options);}
        }
        if(input==null)throw new IOException("请选择支持的位图，或 320×240 的 .rgb565 文件");
        Bitmap out=Bitmap.createBitmap(320,240,Bitmap.Config.ARGB_8888);Canvas c=new Canvas(out);c.drawColor(Color.BLACK);
        float x=320f/input.getWidth(),y=240f/input.getHeight(),s=fit?Math.min(x,y):Math.max(x,y);
        float w=s*input.getWidth(),h=s*input.getHeight(),left=(320-w)/2,top=(240-h)/2;
        c.drawBitmap(input,null,new RectF(left,top,left+w,top+h),new Paint(Paint.FILTER_BITMAP_FLAG));input.recycle();
        short[] data=encode(out);out.recycle();return data;
    }
    private short[] encode(Bitmap b){
        int[] argb=new int[320*240];b.getPixels(argb,0,320,0,0,320,240);short[] data=new short[argb.length];
        for(int i=0;i<data.length;i++){int v=argb[i];data[i]=(short)(((v>>8)&0xf800)|((v>>5)&0x07e0)|((v>>3)&31));}return data;
    }
    private void setPixels(short[] data){
        pixels=data;int[] argb=new int[data.length];for(int i=0;i<data.length;i++){
            int v=data[i]&65535;int r=(v>>11)&31,g=(v>>5)&63,b=v&31;argb[i]=0xff000000|((r<<3|r>>2)<<16)|((g<<2|g>>4)<<8)|(b<<3|b>>2);
        }
        preview=Bitmap.createBitmap(argb,320,240,Bitmap.Config.ARGB_8888);
    }
    private void loadDemo(){
        ++imageGeneration;loading=false;source=null;imageName="示例画面";previewFit=false;
        Bitmap b=Bitmap.createBitmap(320,240,Bitmap.Config.ARGB_8888);Canvas c=new Canvas(b);Paint p=new Paint(3);
        c.drawColor(FOREST);p.setColor(0xff41604a);p.setStrokeWidth(1);
        for(int x=15;x<320;x+=16)c.drawLine(x,0,x,240,p);for(int y=8;y<240;y+=16)c.drawLine(0,y,320,y,p);
        p.setColor(LIME);c.drawCircle(237,70,34,p);p.setColor(0xff6a9572);
        Path hills=new Path();hills.moveTo(0,177);hills.lineTo(84,102);hills.lineTo(146,155);hills.lineTo(212,92);hills.lineTo(320,177);hills.lineTo(320,240);hills.lineTo(0,240);hills.close();c.drawPath(hills,p);
        p.setColor(0xff204c37);Path front=new Path();front.moveTo(0,209);front.lineTo(76,159);front.lineTo(136,197);front.lineTo(217,151);front.lineTo(320,208);front.lineTo(320,240);front.lineTo(0,240);front.close();c.drawPath(front,p);
        p.setColor(WHITE);p.setTypeface(Typeface.create("sans-serif-medium",Typeface.BOLD));p.setTextSize(25);c.drawText("ESL / Panel",19,48,p);
        p.setTypeface(Typeface.MONOSPACE);p.setTextSize(11);c.drawText("DISPLAY STUDIO",20,68,p);c.drawText("320 x 240  /  RGB565",20,219,p);
        setPixels(encode(b));b.recycle();
    }
    @Override protected void onDestroy(){closed=true;resetPersist();ui.removeCallbacksAndMessages(null);images.shutdownNow();if(ble!=null)ble.close();super.onDestroy();}
}
