package com.yuez.yupy;
import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import org.json.*;

/** Fingerprint browser profiles. Flat list, no cards/shadow/toast.
 *  Honest limit shown on page: TLS/IP cannot be changed. */
public class FingerprintActivity extends Activity {
    private LinearLayout list;
    @Override protected void onCreate(Bundle b){
        super.onCreate(b); Ui.applyTheme(this);
        LinearLayout root=Ui.col(this); root.setBackgroundColor(Ui.BG);
        root.addView(Ui.topBar(this,"浏览器",null,true));
        root.addView(Ui.divider(this));
        ScrollView sv=new ScrollView(this); Ui.vFade(sv);
        LinearLayout body=Ui.col(this);
        int pad=Ui.dp(this,20); body.setPadding(pad,Ui.dp(this,12),pad,Ui.dp(this,24));
        TextView note=Ui.text(this,"独立指纹与登录状态 · TLS/IP 改不了",12,Ui.MUTED,false);
        body.addView(note);
        LinearLayout btns=Ui.row(this);
        TextView add=Ui.button(this,"新建配置",true);
        add.setOnClickListener(v->{ JSONArray a=FingerprintStore.list(this);
            a.put(FingerprintStore.randomProfile(null)); FingerprintStore.save(this,a); render(); });
        // vc338: equal-weight buttons; fixed 112dp pair left a
        // huge dead gap in the middle (worse in landscape).
        btns.addView(add,Ui.lp(0,Ui.dp(this,40),1));
        btns.addView(Ui.spacer(this,12,1));
        TextView imp=Ui.button(this,"导入配置",false);
        imp.setOnClickListener(v->importFromClipboard());
        btns.addView(imp,Ui.lp(0,Ui.dp(this,40),1));
        btns.addView(Ui.spacer(this,12,1));
        TextView detect=Ui.button(this,"指纹检测",false);
        detect.setOnClickListener(v->openBrowser(null,"https://browserleaks.com"));
        btns.addView(detect,Ui.lp(0,Ui.dp(this,40),1));
        LinearLayout.LayoutParams bp=Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.topMargin=Ui.dp(this,14); btns.setLayoutParams(bp); body.addView(btns);
        list=Ui.col(this); body.addView(list);
        // vc357: with one profile the lower half was blank.
        // A flat how-it-works section fills it with the limits
        // users actually hit (isolation scope, proxy, export).
        TextView guideHead=Ui.text(this,"怎么用",13,Ui.MUTED,true);
        LinearLayout.LayoutParams ghp=Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT);
        ghp.topMargin=Ui.dp(this,24); ghp.bottomMargin=Ui.dp(this,4);
        guideHead.setLayoutParams(ghp); body.addView(guideHead);
        String[][] guide={
            {"每个配置一套指纹","语言、时区、屏幕尺寸、User-Agent 和登录状态按配置隔离，互不串号。"},
            {"打开即用","点配置行「打开」进入浏览器；浏览器菜单「切换配置」可换一套，当前页会在新配置里重开。"},
            {"绑定代理","配置菜单「绑定代理」填 host:port；不绑时出口 IP 还是本机网络，TLS/IP 改不了。"},
            {"导出与导入","「导出配置」复制 JSON，换设备后在新设备「导入配置」粘贴即可；导入永远新建，不覆盖已有登录状态。"},
            {"删除要小心","删除配置会一并删掉它的登录状态，无法恢复。"},
        };
        for(String[] g:guide){
            body.addView(Ui.divider(this));
            LinearLayout grow=Ui.col(this);
            grow.setPadding(0,Ui.dp(this,10),0,Ui.dp(this,10));
            grow.addView(Ui.text(this,g[0],14,Ui.TEXT,true));
            TextView gsub=Ui.text(this,g[1],12,Ui.MUTED,false);
            gsub.setLineSpacing(0,1.4f);
            LinearLayout.LayoutParams gsp=Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT);
            gsp.topMargin=Ui.dp(this,4); grow.addView(gsub,gsp);
            body.addView(grow);
        }
        body.addView(Ui.divider(this));
        sv.addView(body); root.addView(sv,Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,0,1));
        Ui.safeBottom(root); setContentView(root); render();
    }
    private void openBrowser(JSONObject p,String url){
        Intent i=new Intent(this,BrowserActivity.class);
        if(p!=null)i.putExtra("profile",p.toString());
        if(url!=null)i.putExtra("url",url); startActivity(i);
    }
    /** Import profile JSON from clipboard (single object from
     *  导出配置, or an array). Fields are sanitised/clamped and
     *  every import gets a fresh id, so it can never overwrite
     *  an existing profile's login state. */
    private void importFromClipboard(){
        String text="";
        try{
            android.content.ClipboardManager cm=(android.content.ClipboardManager)
                getSystemService(CLIPBOARD_SERVICE);
            if(cm!=null&&cm.hasPrimaryClip()&&cm.getPrimaryClip().getItemCount()>0){
                CharSequence t=cm.getPrimaryClip().getItemAt(0).coerceToText(this);
                if(t!=null) text=t.toString().trim();
            }
        }catch(Exception ignored){}
        if(text.isEmpty()){ Ui.notice(this,"剪贴板是空的，先复制配置 JSON"); return; }
        if(text.length()>1024*1024){ Ui.notice(this,"剪贴板内容太长，不是配置 JSON"); return; }
        java.util.List<JSONObject> incoming=new java.util.ArrayList<>();
        try{
            if(text.startsWith("[")){
                JSONArray arr=new JSONArray(text);
                for(int i=0;i<arr.length()&&i<50;i++){
                    JSONObject o=FingerprintStore.sanitize(arr.optJSONObject(i));
                    if(o!=null) incoming.add(o);
                }
            }else{
                JSONObject o=FingerprintStore.sanitize(new JSONObject(text));
                if(o!=null) incoming.add(o);
            }
        }catch(Exception ignored){}
        if(incoming.isEmpty()){ Ui.notice(this,"剪贴板里不是有效的配置 JSON"); return; }
        JSONArray a=FingerprintStore.list(this);
        java.util.Set<String> names=new java.util.HashSet<>();
        for(int i=0;i<a.length();i++){
            JSONObject o=a.optJSONObject(i);
            if(o!=null) names.add(o.optString("name"));
        }
        for(JSONObject o:incoming){
            try{
                o.put("id",java.util.UUID.randomUUID().toString().substring(0,8));
                String name=o.optString("name");
                if(names.contains(name)){
                    int n=2;
                    while(names.contains(name+" ("+n+")")) n++;
                    name=name+" ("+n+")";
                    o.put("name",name);
                }
                names.add(name);
            }catch(Exception ignored){}
            a.put(o);
        }
        FingerprintStore.save(this,a); render();
        Ui.notice(this,"已导入 "+incoming.size()+" 个配置");
    }
    private void render(){
        list.removeAllViews(); JSONArray a=FingerprintStore.list(this);
        TextView head=Ui.text(this,"配置 · "+a.length(),13,Ui.MUTED,true);
        LinearLayout.LayoutParams hp=Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT);
        hp.topMargin=Ui.dp(this,20); hp.bottomMargin=Ui.dp(this,4); head.setLayoutParams(hp); list.addView(head);
        if(a.length()==0){ TextView t=Ui.text(this,"还没有配置\n点「新建配置」生成一套随机指纹",14,Ui.MUTED,false);
            t.setGravity(android.view.Gravity.CENTER); t.setLineSpacing(0,1.5f);
            LinearLayout.LayoutParams p=Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT);
            p.topMargin=Ui.dp(this,20); t.setLayoutParams(p); list.addView(t); return; }
        for(int idx=0;idx<a.length();idx++){
            final int i=idx; JSONObject p=a.optJSONObject(idx); if(p==null)continue;
            list.addView(Ui.divider(this));
            LinearLayout row=Ui.row(this); row.setMinimumHeight(Ui.dp(this,64));
            row.setPadding(0,Ui.dp(this,8),0,Ui.dp(this,8));
            LinearLayout texts=Ui.col(this);
            texts.addView(Ui.text(this,p.optString("name"),16,Ui.TEXT,true));
            java.util.List<String> bad=FingerprintStore.consistency(p);
            texts.addView(Ui.text(this,(p.optString("group").isEmpty()?"":p.optString("group")+" · ")
                +p.optString("language")+" · "+p.optString("timezone")
                +" · "+p.optInt("width")+"×"+p.optInt("height")
                +(p.optString("proxy").isEmpty()?"":" · 代理已绑")
                +(bad.isEmpty()?"":" · ⚠"+bad.get(0))
                +(p.optString("note").isEmpty()?"":" · "+p.optString("note")),13,Ui.MUTED,false));
            row.addView(texts,Ui.lp(0,ViewGroup.LayoutParams.WRAP_CONTENT,1));
            TextView open=Ui.text(this,"打开",15,Ui.BLUE,false);
            open.setPadding(Ui.dp(this,12),Ui.dp(this,10),Ui.dp(this,12),Ui.dp(this,10));
            open.setOnClickListener(v->openBrowser(p,null));
            row.addView(open);
            android.widget.ImageView more=Ui.iconBtn(this,R.drawable.ic_dots,"更多");
            more.setOnClickListener(v->menu(v,i,p));
            row.addView(more); list.addView(row);
        }
        list.addView(Ui.divider(this));
    }
    private void menu(View anchor,int idx,JSONObject p){
        java.util.List<Ui.MenuItem> items=new java.util.ArrayList<>();
        items.add(new Ui.MenuItem(0,"打开",()->openBrowser(p,null)));
        items.add(new Ui.MenuItem(0,"重新随机指纹",()->{
            JSONArray a=FingerprintStore.list(this);
            JSONObject n=FingerprintStore.randomProfile(p.optString("name"));
            try{n.put("id",p.optString("id"));n.put("proxy",p.optString("proxy"));
                n.put("group",p.optString("group"));n.put("note",p.optString("note"));}catch(Exception ignored){}
            try{a.put(idx,n);}catch(Exception ignored){}
            FingerprintStore.save(this,a); render(); }));
        items.add(new Ui.MenuItem(0,"绑定代理",()->
            Ui.showInputDialog(this,"绑定代理","host:port（留空解除）",p.optString("proxy"),"保存",v->{
                JSONArray a2=FingerprintStore.list(this); JSONObject q=a2.optJSONObject(idx);
                if(q!=null){try{q.put("proxy",v.trim());}catch(Exception ignored){}}
                FingerprintStore.save(this,a2); render(); })));
        items.add(new Ui.MenuItem(0,"克隆配置",()->{
            JSONArray a=FingerprintStore.list(this);
            try{JSONObject n=new JSONObject(p.toString());
                n.put("id",java.util.UUID.randomUUID().toString().substring(0,8));
                n.put("name",p.optString("name")+" 副本"); a.put(n);}catch(Exception ignored){}
            FingerprintStore.save(this,a); render(); }));
        items.add(new Ui.MenuItem(0,"分组/备注",()->
            Ui.showInputDialog(this,"分组/备注","分组|备注",p.optString("group")+"|"+p.optString("note"),"保存",v->{
                JSONArray a=FingerprintStore.list(this); JSONObject q=a.optJSONObject(idx);
                if(q!=null){String[] parts=v.split("\\|",2);
                    try{q.put("group",parts[0].trim());
                        q.put("note",parts.length>1?parts[1].trim():"");}catch(Exception ignored){}}
                FingerprintStore.save(this,a); render(); })));
        items.add(new Ui.MenuItem(0,"代理连通测试",()->{
            String proxy=p.optString("proxy");
            if(proxy.isEmpty()){Ui.notice(this,"未绑定代理");return;}
            new Thread(()->{ boolean ok=false; long ms=0;
                try{String[] hp=proxy.split(":"); long t0=System.currentTimeMillis();
                    java.net.Socket sk=new java.net.Socket();
                    sk.connect(new java.net.InetSocketAddress(hp[0],
                        Integer.parseInt(hp[1])),5000); sk.close();
                    ok=true; ms=System.currentTimeMillis()-t0;}catch(Exception ignored){}
                final boolean fok=ok; final long fms=ms;
                runOnUiThread(()->Ui.notice(this,fok?"代理通 · "+fms+"ms":"代理不通"));
            }).start(); }));
        items.add(new Ui.MenuItem(0,"导出配置",()->{
            ((android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE))
                .setPrimaryClip(android.content.ClipData.newPlainText("profile",p.toString()));
            Ui.notice(this,"配置 JSON 已复制"); }));
        items.add(new Ui.MenuItem(0,"删除",true,()->
            Ui.showDialog(this,"删除配置","登录状态一并删除。","删除",true,()->{
                JSONArray a2=FingerprintStore.list(this); a2.remove(idx);
                FingerprintStore.save(this,a2);
                FingerprintStore.storageFile(this,p.optString("id")).delete(); render(); })));
        Ui.showMenu(this,anchor,null,items,false);
    }
    @Override protected void onResume(){ super.onResume(); Ui.recreateIfThemeStale(this); }
}
