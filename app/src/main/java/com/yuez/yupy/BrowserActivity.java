package com.yuez.yupy;
import android.app.Activity;
import android.content.*;
import android.app.DownloadManager;
import android.net.Uri;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.view.*;
import android.webkit.*;
import android.widget.*;
import org.json.*;
import java.io.File;
import java.lang.ref.WeakReference;
import java.util.*;

/** 浏览器窗口：地址栏/多标签/书签/历史/下载/查找/桌面模式/无痕/配置切换。
 *  扁平无阴影无 Toast。标签页跨返回保留（静态保留），WebView 用
 *  applicationContext 创建，避免保留旧 Activity 泄漏/窗口失效；
 *  回调经当前宿主 Activity 更新界面。 */
public class BrowserActivity extends Activity {
    private static final List<WebView> TABS=new ArrayList<>();
    private static final Map<WebView,JSONObject> TAB_PROFILE=new HashMap<>();
    private static final Map<WebView,String> TAB_MOBILE_UA=new HashMap<>();
    // vc364: incognito is per-tab (tabs opened while the mode
    // is on), not a global flag read at page-finish time --
    // toggling the mode off used to retroactively record
    // history/cookies for incognito tabs, and toggling it on
    // suppressed recording for normal tabs. CookieManager is
    // still a process-wide jar (no per-tab profile without
    // androidx.webkit), so cookie acceptance follows the
    // current tab; background-tab loads can still share it.
    private static final Set<WebView> TAB_INCOGNITO=new HashSet<>();
    private static final int MAX_TABS=20;
    private static int curIdx=0;
    private static JSONObject profile;
    // vc366: which profile's cookies the process-wide
    // CookieManager jar currently holds ("" = default/none).
    // restoreCookies used to only ADD the new profile's
    // cookies, so switching A->B kept A's cookies in the jar:
    // B's pages sent A's session cookies and saveCookies then
    // filed them into B's storage. The jar is now cleared
    // before the target profile is restored.
    private static String jarProfileId = null;
    private static boolean desktop=false, incognito=false, homeShowing=false;
    private static WeakReference<BrowserActivity> hostRef;

    private EditText addr; private FrameLayout holder;
    private TextView tabCount, backBtn, fwdBtn;
    private ProgressBar progress;
    private LinearLayout findBar; private EditText findInput; private TextView findCount;
    private ValueCallback<Uri[]> fileCallback;
    private static final int REQ_FILE=41;
    private static final String DESKTOP_UA=
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/130.0 Safari/537.36";

    private static BrowserActivity host(){
        BrowserActivity a=hostRef==null?null:hostRef.get();
        return (a==null||a.isDestroyed()||a.isFinishing())?null:a;
    }
    private WebView cur(){ return TABS.isEmpty()?null:TABS.get(Math.min(curIdx,TABS.size()-1)); }
    private static String profileId(JSONObject p){ return p==null?"":p.optString("id"); }

    @Override protected void onCreate(Bundle b){
        super.onCreate(b); Ui.applyTheme(this); hostRef=new WeakReference<>(this);
        JSONObject intentProfile=null; String url=getIntent().getStringExtra("url");
        try{ String pj=getIntent().getStringExtra("profile");
            if(pj!=null)intentProfile=new JSONObject(pj); }catch(Exception ignored){}
        LinearLayout root=Ui.col(this); root.setBackgroundColor(Ui.BG);
        holder=new FrameLayout(this);
        root.addView(holder,Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,0,1));
        progress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100); progress.setVisibility(View.GONE);
        progress.getProgressDrawable().setTint(Ui.BLUE);
        root.addView(progress,Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,Ui.dp(this,2)));
        root.addView(buildFindBar());
        root.addView(Ui.divider(this));
        LinearLayout bar=Ui.row(this); int pad=Ui.dp(this,10);
        bar.setPadding(pad,Ui.dp(this,8),pad,Ui.dp(this,4));
        addr=new EditText(this); addr.setSingleLine(true); addr.setTextSize(14);
        addr.setTextColor(Ui.TEXT); addr.setHintTextColor(Ui.MUTED);
        addr.setHint(I18n.t(this, "搜索或输入网址")); addr.setSelectAllOnFocus(true);
        addr.setBackground(Ui.bgStroke(Ui.CARD,Ui.BORDER,20,this));
        addr.setPadding(Ui.dp(this,14),Ui.dp(this,9),Ui.dp(this,14),Ui.dp(this,9));
        addr.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_GO);
        addr.setInputType(android.text.InputType.TYPE_CLASS_TEXT
            |android.text.InputType.TYPE_TEXT_VARIATION_URI);
        addr.setOnEditorActionListener((v,a,e)->{load(addr.getText().toString());return true;});
        addr.setOnFocusChangeListener((v,has)->{if(has)addr.post(addr::selectAll);});
        addr.setOnClickListener(v->addr.selectAll());
        bar.addView(addr,Ui.lp(0,Ui.dp(this,42),1));
        android.widget.ImageView moreBtn=Ui.iconBtn(this,R.drawable.ic_dots,"更多");
        moreBtn.setOnClickListener(v->showMenu(v));
        bar.addView(moreBtn);
        root.addView(bar);
        LinearLayout bottom=Ui.row(this); bottom.setGravity(Gravity.CENTER);
        bottom.setPadding(pad,Ui.dp(this,2),pad,Ui.dp(this,4));
        backBtn=iconBtn("‹",26,v->{WebView w=cur(); if(w!=null&&w.canGoBack())w.goBack();});
        bottom.addView(backBtn,Ui.lp(0,Ui.dp(this,44),1));
        fwdBtn=iconBtn("›",26,v->{WebView w=cur(); if(w!=null&&w.canGoForward())w.goForward();});
        bottom.addView(fwdBtn,Ui.lp(0,Ui.dp(this,44),1));
        bottom.addView(iconBtn("↻",20,v->{WebView w=cur();
            if(homeShowing||w==null||w.getUrl()==null)return; w.reload();}),Ui.lp(0,Ui.dp(this,44),1));
        tabCount=Ui.text(this,"1",13,Ui.TEXT,true); tabCount.setGravity(Gravity.CENTER);
        tabCount.setBackground(Ui.bgStroke(Ui.BG,Ui.MUTED,6,this));
        tabCount.setOnClickListener(v->showTabs()); Ui.pressable(tabCount);
        FrameLayout tabWrap=new FrameLayout(this);
        tabWrap.addView(tabCount,new FrameLayout.LayoutParams(
            Ui.dp(this,44),Ui.dp(this,32),Gravity.CENTER));
        bottom.addView(tabWrap,Ui.lp(0,Ui.dp(this,44),1));
        bottom.addView(iconBtn("⌂",20,v->showHome()),Ui.lp(0,Ui.dp(this,44),1));
        bottom.addView(iconBtn("＋",20,v->newTab(null)),Ui.lp(0,Ui.dp(this,44),1));
        root.addView(bottom);
        Ui.safeBottom(root); setContentView(root);

        if(TABS.isEmpty()){
            profile=intentProfile; switchCookies(profile);
            newTab(url);
        }else if(!profileId(intentProfile).equals(profileId(profile))){
            // 从配置列表打开另一个配置：必须真的切换，不能被旧标签顶掉
            profile=intentProfile; switchCookies(profile);
            newTab(url);
        }else if(url!=null&&!url.equals(cur()==null?null:cur().getUrl())){
            newTab(url); // 显式打开新地址（如指纹检测）开新标签
        }else{
            for(WebView w:TABS){ ViewGroup par=(ViewGroup)w.getParent();
                if(par!=null)par.removeView(w); }
            if(homeShowing)showHome(); else showCur();
        }
        applyCookiePolicy();
        refreshChrome();
    }

    private LinearLayout buildFindBar(){
        findBar=Ui.row(this); findBar.setVisibility(View.GONE);
        int pad=Ui.dp(this,10); findBar.setPadding(pad,Ui.dp(this,6),pad,Ui.dp(this,6));
        findInput=new EditText(this); findInput.setSingleLine(true); findInput.setTextSize(14);
        findInput.setTextColor(Ui.TEXT); findInput.setHintTextColor(Ui.MUTED);
        findInput.setHint(I18n.t(this, "页内查找"));
        findInput.setBackground(Ui.bgStroke(Ui.CARD,Ui.BORDER,10,this));
        findInput.setPadding(Ui.dp(this,12),Ui.dp(this,7),Ui.dp(this,12),Ui.dp(this,7));
        findInput.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        findInput.setOnEditorActionListener((v,a,e)->{runFind();return true;});
        findBar.addView(findInput,Ui.lp(0,Ui.dp(this,38),1));
        findCount=Ui.text(this,"",12,Ui.MUTED,false); findCount.setGravity(Gravity.CENTER);
        findBar.addView(findCount,Ui.lp(Ui.dp(this,56),Ui.dp(this,38)));
        TextView fp=iconBtn("‹",20,v->{WebView w=cur(); if(w!=null)w.findNext(false);});
        fp.setMinWidth(Ui.dp(this,38)); findBar.addView(fp);
        TextView fn=iconBtn("›",20,v->{WebView w=cur(); if(w!=null)w.findNext(true);});
        fn.setMinWidth(Ui.dp(this,38)); findBar.addView(fn);
        TextView fc=iconBtn("✕",15,v->closeFind());
        fc.setMinWidth(Ui.dp(this,38)); findBar.addView(fc);
        return findBar;
    }
    private void runFind(){ WebView w=cur(); String q=findInput.getText().toString();
        if(w==null||q.isEmpty()){findCount.setText("");return;} w.findAllAsync(q); }
    private void openFind(){ findBar.setVisibility(View.VISIBLE);
        findInput.requestFocus();
        ((android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE))
            .showSoftInput(findInput,0); runFind(); }
    private void closeFind(){ findBar.setVisibility(View.GONE);
        WebView w=cur(); if(w!=null)w.clearMatches(); findCount.setText(""); }

    private TextView iconBtn(String t,float sp,View.OnClickListener l){
        TextView v=Ui.text(this,t,sp,Ui.TEXT,false); v.setGravity(Gravity.CENTER);
        v.setMinWidth(Ui.dp(this,44)); v.setMinHeight(Ui.dp(this,44));
        v.setOnClickListener(l); Ui.pressable(v); return v;
    }
    private void refreshChrome(){
        WebView w=cur();
        if(tabCount!=null)tabCount.setText(String.valueOf(Math.max(1,TABS.size())));
        if(backBtn!=null)backBtn.setAlpha(w!=null&&w.canGoBack()?1f:0.3f);
        if(fwdBtn!=null)fwdBtn.setAlpha(w!=null&&w.canGoForward()?1f:0.3f);
        if(addr!=null)addr.setHint(I18n.t(this, incognito?"无痕 · 搜索或输入网址":"搜索或输入网址"));
    }

    private WebView makeWeb(JSONObject tabProfile){
        boolean incogTab=incognito;
        WebView web=new WebView(getApplicationContext()); WebSettings s=web.getSettings();
        s.setJavaScriptEnabled(true);
        // Incognito tabs get no persistent DOM storage or HTTP
        // cache: both used to survive the session on disk.
        s.setDomStorageEnabled(!incogTab);
        if(incogTab)s.setCacheMode(WebSettings.LOAD_NO_CACHE);
        if(incogTab)TAB_INCOGNITO.add(web);
        s.setAllowFileAccess(false); s.setLoadWithOverviewMode(true); s.setUseWideViewPort(true);
        s.setBuiltInZoomControls(true); s.setDisplayZoomControls(false);
        s.setSupportZoom(true);
        if(tabProfile!=null&&!tabProfile.optString("userAgent").isEmpty())
            s.setUserAgentString(tabProfile.optString("userAgent"));
        TAB_MOBILE_UA.put(web,s.getUserAgentString());
        if(desktop)s.setUserAgentString(DESKTOP_UA);
        TAB_PROFILE.put(web,tabProfile);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web,!incogTab);
        web.setDownloadListener((url,ua,cd,mime,len)->{
            BrowserActivity h=host(); if(h!=null)h.download(url,cd,mime,web); });
        web.setFindListener((active,total,done)->{ BrowserActivity h=host();
            if(h!=null&&h.findCount!=null)
                h.findCount.setText(I18n.t(this, total==0?"无结果":(active+1)+"/"+total)); });
        web.setWebViewClient(new WebViewClient(){
            @Override public void onPageStarted(WebView v,String url,Bitmap f){
                JSONObject p=TAB_PROFILE.get(v);
                if(p!=null)v.evaluateJavascript(FingerprintStore.injection(p),null);
                BrowserActivity h=host();
                if(h!=null&&v==h.cur()&&!homeShowing){
                    h.addr.setText(url);
                    h.progress.setVisibility(View.VISIBLE); h.refreshChrome(); }
            }
            @Override public void onPageFinished(WebView v,String url){
                JSONObject p=TAB_PROFILE.get(v);
                if(p!=null)v.evaluateJavascript(FingerprintStore.injection(p),null);
                if(!TAB_INCOGNITO.contains(v)){ saveCookies(v,url); addHistory(url,v.getTitle()); }
                BrowserActivity h=host();
                if(h!=null&&v==h.cur()&&!homeShowing){
                    if(url!=null&&!url.startsWith("data:"))h.addr.setText(url);
                    h.progress.setVisibility(View.GONE); h.refreshChrome(); }
            }
            @Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest req){
                String url=req.getUrl().toString();
                String scheme=req.getUrl().getScheme();
                if((scheme!=null&&(scheme.equals("http")||scheme.equals("https")))
                        &&isDownloadUrl(url)){
                    BrowserActivity h=host();
                    if(h!=null)h.download(url,null,null,v);
                    return true;
                }
                if(scheme==null||scheme.equals("http")||scheme.equals("https")
                        ||scheme.equals("about")||scheme.equals("data")||scheme.equals("blob"))
                    return false;
                BrowserActivity h=host();
                if(h!=null){ try{ h.startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(url))); }
                    catch(Exception e){ Ui.notice(h,"没有应用能打开这个链接"); } }
                return true;
            }
            @Override public void onReceivedError(WebView v,WebResourceRequest req,WebResourceError e){
                if(!req.isForMainFrame())return;
                String url=req.getUrl().toString();
                if(url.startsWith("data:"))return;
                String desc=e.getDescription()==null?"":e.getDescription().toString();
                String html="<meta name='viewport' content='width=device-width,initial-scale=1'>"
                    +"<body style='font-family:sans-serif;padding:48px 28px;color:#333'>"
                    +"<h3>页面打不开</h3><p style='color:#888;word-break:break-all'>"
                    +android.text.TextUtils.htmlEncode(url)+"</p><p style='color:#888'>"
                    +android.text.TextUtils.htmlEncode(desc)+"</p>"
                    +"<p><a href='"+android.text.TextUtils.htmlEncode(url)+"'>重试</a></p></body>";
                v.loadDataWithBaseURL(null,html,"text/html","utf-8",null);
                BrowserActivity h=host();
                if(h!=null&&v==h.cur()&&!homeShowing){
                    if(url!=null&&!url.startsWith("data:"))h.addr.setText(url);
                    h.progress.setVisibility(View.GONE); h.refreshChrome(); }
            }
            @Override public void onReceivedSslError(WebView v,SslErrorHandler handler,
                    android.net.http.SslError error){
                handler.cancel();
                BrowserActivity h=host();
                if(h!=null)Ui.notice(h,"证书有问题，已停止打开");
            }
        });
        web.setWebChromeClient(new WebChromeClient(){
            @Override public void onProgressChanged(WebView v,int p){
                BrowserActivity h=host();
                if(h!=null&&v==h.cur()&&!homeShowing){
                    h.progress.setProgress(p);
                    h.progress.setVisibility(p>=100?View.GONE:View.VISIBLE);
                    if(p>=100)h.refreshChrome(); }
            }
            @Override public void onReceivedTitle(WebView v,String title){
                if(!TAB_INCOGNITO.contains(v))updateHistoryTitle(v.getUrl(),title);
                BrowserActivity h=host();
                if(h!=null&&v==h.cur())h.refreshChrome();
            }
            @Override public boolean onJsAlert(WebView v,String url,String msg,JsResult r){
                BrowserActivity h=host(); if(h==null){r.cancel();return true;}
                android.app.Dialog d=Ui.showDialog(h,"网页提示",msg,null,
                    new String[]{"知道了"},new boolean[]{false},
                    new Ui.DialogButton[]{()->r.confirm()});
                if(d!=null)d.setCancelable(false);
                return true;
            }
            @Override public boolean onJsConfirm(WebView v,String url,String msg,JsResult r){
                BrowserActivity h=host(); if(h==null){r.cancel();return true;}
                android.app.Dialog d=Ui.showDialog(h,"网页确认",msg,null,
                    new String[]{"取消","确定"},new boolean[]{false,false},
                    new Ui.DialogButton[]{()->r.cancel(),()->r.confirm()});
                if(d!=null)d.setCancelable(false);
                return true;
            }
            @Override public boolean onJsPrompt(WebView v,String url,String msg,
                    String def,JsPromptResult r){
                BrowserActivity h=host(); if(h==null){r.cancel();return true;}
                EditText input=Ui.input(h,"",def==null?"":def);
                android.app.Dialog d=Ui.showDialog(h,"网页输入",msg,input,
                    new String[]{"取消","确定"},new boolean[]{false,false},
                    new Ui.DialogButton[]{()->r.cancel(),
                        ()->r.confirm(input.getText().toString())});
                if(d!=null)d.setCancelable(false);
                return true;
            }
            @Override public boolean onShowFileChooser(WebView v,ValueCallback<Uri[]> cb,
                    FileChooserParams params){
                BrowserActivity h=host(); if(h==null){cb.onReceiveValue(null);return true;}
                if(h.fileCallback!=null)h.fileCallback.onReceiveValue(null);
                h.fileCallback=cb;
                Intent i=new Intent(Intent.ACTION_GET_CONTENT);
                // Honour the page's accept types and multiple
                // selection instead of always */* single file.
                String[] accept=params==null?null:params.getAcceptTypes();
                java.util.List<String> types=new java.util.ArrayList<>();
                if(accept!=null)for(String t:accept){
                    if(t!=null&&t.contains("/"))types.add(t.trim()); }
                if(types.size()==1)i.setType(types.get(0));
                else{ i.setType("*/*");
                    if(!types.isEmpty())i.putExtra(Intent.EXTRA_MIME_TYPES,
                        types.toArray(new String[0])); }
                if(params!=null&&params.getMode()
                        ==FileChooserParams.MODE_OPEN_MULTIPLE)
                    i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                try{ h.startActivityForResult(Intent.createChooser(i,"选择文件"),REQ_FILE); }
                catch(Exception e){ h.fileCallback=null; cb.onReceiveValue(null); }
                return true;
            }
        });
        return web;
    }
    @Override protected void onActivityResult(int req,int res,Intent data){
        super.onActivityResult(req,res,data);
        if(req==REQ_FILE&&fileCallback!=null){
            Uri[] out=null;
            if(res==RESULT_OK&&data!=null){
                if(data.getClipData()!=null&&data.getClipData().getItemCount()>0){
                    out=new Uri[data.getClipData().getItemCount()];
                    for(int i=0;i<out.length;i++)
                        out[i]=data.getClipData().getItemAt(i).getUri();
                }else if(data.getData()!=null)out=new Uri[]{data.getData()};
            }
            fileCallback.onReceiveValue(out); fileCallback=null;
        }
    }
    private void applyCookiePolicy(){
        WebView w=cur();
        CookieManager.getInstance().setAcceptCookie(
            w==null||!TAB_INCOGNITO.contains(w));
        for(WebView t:TABS)CookieManager.getInstance()
            .setAcceptThirdPartyCookies(t,!TAB_INCOGNITO.contains(t));
    }
    private void newTab(String url){
        // vc364: tabs were unbounded; every tab is a live
        // WebView, so cap them and reuse the current tab for
        // an explicit URL instead of piling up more.
        if(TABS.size()>=MAX_TABS){
            if(url!=null&&!url.isEmpty()){ load(url); return; }
            Ui.notice(this,"标签页已达上限（"+MAX_TABS+"），先关闭一些");
            return;
        }
        WebView w=makeWeb(profile); TABS.add(w); curIdx=TABS.size()-1;
        applyCookiePolicy();
        if(url==null||url.isEmpty())showHome();
        else{ homeShowing=false; showCur(); load(url); }
        refreshChrome();
    }
    private void showCur(){
        holder.removeAllViews(); WebView w=cur();
        if(w!=null){ ViewGroup par=(ViewGroup)w.getParent();
            if(par!=null)par.removeView(w);
            holder.addView(w,Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT)); }
        if(w!=null&&w.getUrl()!=null&&!w.getUrl().startsWith("data:"))addr.setText(w.getUrl());
        refreshChrome();
    }
    private void showTabs(){
        List<Ui.MenuItem> items=new ArrayList<>();
        for(int i=0;i<TABS.size();i++){ final int idx=i; WebView w=TABS.get(i);
            String t=w.getTitle(); if(t==null||t.isEmpty())t=w.getUrl();
            if(t==null||t.isEmpty()||t.startsWith("data:"))t="新标签";
            items.add(new Ui.MenuItem(0,(idx==curIdx?"✓ ":"")+t,
                ()->{curIdx=idx; homeShowing=false;
                    JSONObject tp=TAB_PROFILE.get(TABS.get(idx));
                    if(!TAB_INCOGNITO.contains(TABS.get(idx))
                            && !profileId(tp).equals(jarProfileId)){
                        profile=tp; switchCookies(tp);
                    }
                    showCur(); applyCookiePolicy();})); }
        items.add(new Ui.MenuItem(0,"新建标签",()->newTab(null)));
        items.add(new Ui.MenuItem(0,"关闭当前标签",true,()->{
            WebView w=TABS.remove(curIdx);
            TAB_PROFILE.remove(w); TAB_MOBILE_UA.remove(w);
            if(TAB_INCOGNITO.remove(w)){
                // vc374: clearCache(true)/clearFormData() are
                // process-wide and wiped normal tabs too.
                w.clearHistory();
            }
            w.destroy(); applyCookiePolicy();
            curIdx=Math.max(0,curIdx-1);
            if(TABS.isEmpty())newTab(null);
            // vc357: closing a tab from the home page used to
            // jump into the next tab's page unasked.
            else if(homeShowing)showHome();
            else{ homeShowing=false; showCur(); } }));
        Ui.showMenu(this,tabCount,"标签页",items,false);
    }
    private void showHome(){
        homeShowing=true;
        LinearLayout home=Ui.col(this); home.setBackgroundColor(Ui.BG);
        int pad=Ui.dp(this,24); home.setPadding(pad,Ui.dp(this,40),pad,pad);
        TextView logo=Ui.text(this,"PyNova 浏览器",22,Ui.TEXT,true);
        home.addView(logo);
        TextView sub=Ui.text(this,incognito?"无痕模式 · 不记历史":"极简 · 快速 · 配置隔离",13,Ui.MUTED,false);
        LinearLayout.LayoutParams sp2=Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT);
        sp2.topMargin=Ui.dp(this,6); sp2.bottomMargin=Ui.dp(this,18); sub.setLayoutParams(sp2);
        home.addView(sub);
        String[][] links={{"百度","baidu.com","https://www.baidu.com"},
            {"GitHub","github.com","https://github.com"},
            {"哔哩哔哩","bilibili.com","https://www.bilibili.com"},
            {"知乎","zhihu.com","https://www.zhihu.com"},
            {"example","example.com","https://example.com"},
            {"指纹检测","browserleaks.com","https://browserleaks.com"}};
        for(String[] link:links){ final String u=link[2];
            home.addView(Ui.divider(this));
            LinearLayout row=Ui.row(this); row.setMinimumHeight(Ui.dp(this,52));
            row.addView(Ui.text(this,link[0],15,Ui.TEXT,false),Ui.lp(0,ViewGroup.LayoutParams.WRAP_CONTENT,1));
            row.addView(Ui.text(this,link[1],12,Ui.MUTED,false));
            TextView chev=Ui.text(this,"›",18,Ui.MUTED,false);
            chev.setPadding(Ui.dp(this,10),0,0,0); row.addView(chev);
            row.setOnClickListener(v->load(u)); Ui.pressable(row);
            home.addView(row); }
        home.addView(Ui.divider(this));
        // vc357: home lower half was blank; recent history
        // (already recorded) fills it usefully. Never in
        // incognito, and capped so links stay primary.
        if(!incognito){
            JSONArray hist=jsonArr("history");
            int shown=0;
            for(int i=0;i<hist.length()&&shown<5;i++){
                JSONObject o=hist.optJSONObject(i); if(o==null)continue;
                final String u=o.optString("url");
                if(u.isEmpty())continue;
                if(shown==0){
                    TextView rh=Ui.text(this,"最近访问",13,Ui.MUTED,true);
                    LinearLayout.LayoutParams rhp=Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT);
                    rhp.topMargin=Ui.dp(this,22); rhp.bottomMargin=Ui.dp(this,6);
                    rh.setLayoutParams(rhp); home.addView(rh);
                }
                home.addView(Ui.divider(this));
                LinearLayout row=Ui.row(this); row.setMinimumHeight(Ui.dp(this,52));
                String name=o.optString("title",u);
                TextView nameView=Ui.text(this,name,15,Ui.TEXT,false);
                nameView.setMaxLines(1);
                nameView.setEllipsize(android.text.TextUtils.TruncateAt.END);
                row.addView(nameView,Ui.lp(0,ViewGroup.LayoutParams.WRAP_CONTENT,1));
                String hostName=u;
                try{ String hn=new java.net.URL(u).getHost();
                    if(hn!=null&&!hn.isEmpty())hostName=hn; }catch(Exception ignored){}
                row.addView(Ui.text(this,hostName,12,Ui.MUTED,false));
                row.setOnClickListener(v->load(u)); Ui.pressable(row);
                home.addView(row); shown++;
            }
            if(shown>0)home.addView(Ui.divider(this));
        }
        ScrollView homeScroll=new ScrollView(this);
        Ui.vFade(homeScroll);
        homeScroll.addView(home);
        holder.removeAllViews(); holder.addView(homeScroll,
            Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT));
        addr.setText(""); refreshChrome();
    }
    static String normalize(String input){
        if(input==null)return null; String url=input.trim();
        if(url.isEmpty())return null;
        // vc357: scheme case (HTTP://example.com used to become
        // a Baidu search), bracketed IPv6, underscore hosts
        // (my_host.local), spaces inside an otherwise-URL path,
        // and out-of-range ports are all handled now.
        String lower=url.toLowerCase(java.util.Locale.ROOT);
        if(lower.startsWith("http://")||lower.startsWith("https://")){
            // vc372: an out-of-range port in a full URL used
            // to load and fail; bare hosts already searched.
            String authority=url.substring(url.indexOf("://")+3);
            if(!validPort(authority))
                return "https://www.baidu.com/s?wd="+Uri.encode(url);
            return url.replace(" ","%20").replace("\u3000","%20");
        }
        if(lower.startsWith("about:")||lower.startsWith("data:"))
            return url.replace(" ","%20").replace("\u3000","%20");
        if(url.contains(" ")||url.contains("\u3000")){
            String head=url.split("[ \u3000]")[0];
            if(head.contains(".")||head.contains(":")
                    ||head.equalsIgnoreCase("localhost")){
                String joined=normalize(url.replace(" ","%20")
                        .replace("\u3000","%20"));
                // "3.14 是什么" is a search, not a host: the
                // %20 form fell back to search and double-
                // encoded the space. Search the original.
                if(joined!=null&&joined.startsWith(
                        "https://www.baidu.com/s?wd="))
                    return "https://www.baidu.com/s?wd="
                            +Uri.encode(url);
                return joined;
            }
            return "https://www.baidu.com/s?wd="+Uri.encode(url);
        }
        if(url.matches("(?i)\\[[0-9a-f:]+\\](:\\d+)?([/?#].*)?"))
            return validPort(url)?"http://"+url
                    :"https://www.baidu.com/s?wd="+Uri.encode(url);
        if(url.matches("(?i)(localhost|\\d{1,3}(\\.\\d{1,3}){3})(:\\d+)?(/.*)?"))
            return validPort(url)&&validIpv4(url)?"http://"+url
                    :"https://www.baidu.com/s?wd="+Uri.encode(url);
        // vc364: Unicode domains (\u4e2d\u6587.com) used to fall
        // through to Baidu search; a trailing-dot FQDN did too,
        // and a bare intranet host:port was searched instead of
        // opened. Host labels may be Unicode letters/digits,
        // '-' or '_'; the host is punycoded for loading.
        int cut=url.length();
        for(int i=0;i<url.length();i++){
            char ch=url.charAt(i);
            if(ch=='/'||ch=='?'||ch=='#'){cut=i;break;}
        }
        String hostPort=url.substring(0,cut);
        String rest=url.substring(cut);
        // vc372: userinfo (user:pass@example.com) used to
        // fail the host test and become a search.
        String userinfo="";
        int at=hostPort.lastIndexOf('@');
        // Only user:pass@ is clearly a URL; a bare
        // user@example.com is an email search.
        if(at>0&&hostPort.substring(0,at).contains(":")){
            userinfo=hostPort.substring(0,at+1);
            hostPort=hostPort.substring(at+1);
        }
        String host=hostPort,port=null;
        int colon=hostPort.lastIndexOf(':');
        if(colon>0){
            String p=hostPort.substring(colon+1);
            if(p.isEmpty()){
                // example.com: / example.com:/path -- the
                // empty port is dropped, not searched.
                host=hostPort.substring(0,colon);
            }else if(p.chars().allMatch(Character::isDigit)){
                host=hostPort.substring(0,colon); port=p;
            }
        }
        if(host.endsWith("."))host=host.substring(0,host.length()-1);
        String[] labels=host.split("\\.",-1);
        boolean hostOk=labels.length>=1&&!host.isEmpty();
        for(String label:labels){
            if(label.isEmpty()){hostOk=false;break;}
            for(int i=0;i<label.length();i++){
                char ch=label.charAt(i);
                if(!Character.isLetterOrDigit(ch)&&ch!='-'&&ch!='_'){
                    hostOk=false;break;
                }
            }
            if(!hostOk)break;
        }
        // vc374: a purely numeric dotted string (3.14 /
        // 1.2.3) is a version/number search, not a host --
        // unless it is a real IPv4 (handled above).
        boolean numericDotted374 = labels.length >= 2;
        for (String label374 : labels) {
            if (label374.isEmpty()) { numericDotted374 = false; break; }
            for (int i374 = 0; i374 < label374.length(); i374++) {
                if (!Character.isDigit(label374.charAt(i374))) {
                    numericDotted374 = false; break;
                }
            }
            if (!numericDotted374) break;
        }
        if (numericDotted374 && port == null && rest.isEmpty()
                && userinfo.isEmpty()) {
            return "https://www.baidu.com/s?wd=" + Uri.encode(url);
        }
        if(hostOk&&(labels.length>=2||port!=null
                ||!rest.isEmpty()||!userinfo.isEmpty())){
            if(!validPort(url))
                return "https://www.baidu.com/s?wd="+Uri.encode(url);
            String ascii=host;
            boolean nonAscii=false;
            for(int i=0;i<host.length();i++)
                if(host.charAt(i)>127){nonAscii=true;break;}
            if(nonAscii){
                try{ascii=java.net.IDN.toASCII(host);}
                catch(Exception e){
                    return "https://www.baidu.com/s?wd="
                        +Uri.encode(url);
                }
            }
            String scheme=labels.length==1?"http":"https";
            return scheme+"://"+userinfo+ascii
                +(port==null?"":":"+port)+rest;
        }
        return "https://www.baidu.com/s?wd="+Uri.encode(url);
    }
    private static boolean validIpv4(String url){
        String host=url.split("[:/?#]")[0];
        if(host.equalsIgnoreCase("localhost"))return true;
        for(String octet:host.split("\\.")){
            try{if(Integer.parseInt(octet)>255)return false;}
            catch(Exception e){return false;}
        }
        return true;
    }
    private static boolean validPort(String url){
        // vc365 batch5: only the authority's port counts --
        // "example.com/path:99999" used to be sent to search
        // because the path colon matched the port pattern.
        String authority=url;
        int cut=authority.length();
        for(int i=0;i<authority.length();i++){
            char ch=authority.charAt(i);
            if(ch=='/'||ch=='?'||ch=='#'){cut=i;break;}
        }
        authority=authority.substring(0,cut);
        int colon=authority.lastIndexOf(':');
        if(authority.startsWith("[")){
            int close=authority.indexOf(']');
            colon=close>=0&&close+1<authority.length()
                    &&authority.charAt(close+1)==':'?close+1:-1;
        }
        if(colon<0||colon==authority.length()-1)return true;
        String p=authority.substring(colon+1);
        for(int i=0;i<p.length();i++)
            if(!Character.isDigit(p.charAt(i)))return true;
        try{ int port=Integer.parseInt(p);
            return port>0&&port<=65535; }
        catch(Exception e){ return false; }
    }
    private static boolean isDownloadUrl(String url){
        String path=url.split("[?#]")[0].toLowerCase(java.util.Locale.ROOT);
        for(String ext:new String[]{".zip",".apk",".pdf",".tar",".gz",".tgz",
                ".7z",".rar",".whl",".mp3",".mp4",".doc",".docx",".xls",
                ".xlsx",".ppt",".pptx",".bin",".exe",".dmg"})
            if(path.endsWith(ext))return true;
        return false;
    }
    private void load(String input){
        String url=normalize(input); if(url==null)return;
        if(isDownloadUrl(url)){ download(url,null,null,cur());
            String curUrl=freshUrl(); addr.setText(curUrl);
            WebView cw=cur(); if(cw!=null)cw.requestFocus();
            else addr.clearFocus(); return; }
        homeShowing=false;
        // vc362: showCur() rewrites addr from the WebView's
        // current (old) URL, so set the typed URL after it;
        // and move focus to the WebView instead of
        // clearFocus() -- clearFocus handed focus to the
        // back button, so the Enter key-up that submitted
        // the address then activated "back" and the browser
        // returned to the previous page (typed example.net
        // loaded, then example.com came back on top).
        showCur(); addr.setText(url);
        WebView w=cur();
        if(w!=null){ w.requestFocus(); w.loadUrl(url); }
        else addr.clearFocus();
    }
    private SharedPreferences sp(){return getSharedPreferences("yupy_browser",MODE_PRIVATE);}
    private JSONArray jsonArr(String k){try{return new JSONArray(sp().getString(k,"[]"));}catch(Exception e){return new JSONArray();}}
    private void putFirst(String key,String url,String title,int cap){
        JSONArray a=jsonArr(key); JSONArray out=new JSONArray();
        try{JSONObject o=new JSONObject();o.put("url",url);o.put("title",title==null||title.isEmpty()?url:title);out.put(o);
            for(int i=0;i<a.length()&&out.length()<cap;i++){JSONObject x=a.optJSONObject(i);
                if(x!=null&&!url.equals(x.optString("url")))out.put(x);}
        }catch(Exception ignored){}
        // History write on every page load: apply(), not a
        // synchronous commit() on the UI thread.
        sp().edit().putString(key,out.toString()).apply();
    }
    private void addHistory(String url,String title){
        if(url==null||url.startsWith("about:")||url.startsWith("data:")
                ||url.startsWith("blob:")||url.startsWith("javascript:"))return;
        BrowserActivity h=host(); if(h==null)return;
        h.putFirst("history",url,title,100);
    }
    private static void updateHistoryTitle(String url,String title){
        BrowserActivity h=host();
        if(h==null||url==null||title==null||title.isEmpty())return;
        JSONArray a=h.jsonArr("history");
        for(int i=0;i<a.length();i++){JSONObject x=a.optJSONObject(i);
            if(x!=null&&url.equals(x.optString("url"))){
                if(!title.equals(x.optString("title"))){
                    try{x.put("title",title);}catch(Exception ignored){}
                    h.sp().edit().putString("history",a.toString()).apply();
                }
                return; }}
    }
    /** vc375: remove one entry by url (putFirst dedupes by
     *  url, so this removes exactly that row). */
    static JSONArray removeByUrl375(JSONArray a,String url){
        JSONArray out=new JSONArray();
        for(int i=0;i<a.length();i++){JSONObject o=a.optJSONObject(i);
            if(o!=null&&!url.equals(o.optString("url")))out.put(o);}
        return out;
    }
    private void showList(String title,String key){
        JSONArray a=jsonArr(key); List<Ui.MenuItem> items=new ArrayList<>();
        boolean isDownloads=key.equals("downloads");
        for(int i=0;i<a.length();i++){JSONObject o=a.optJSONObject(i); if(o==null)continue;
            String u=o.optString("url"); String name=o.optString("title",u);
            // vc375: each row opens a submenu -- before, the
            // only delete was 清空全部, so one bad bookmark
            // meant wiping every bookmark/history entry.
            List<Ui.MenuItem> sub=new ArrayList<>();
            sub.add(new Ui.MenuItem(0,isDownloads?"打开下载管理":"打开",()->{
                if(isDownloads){
                    try{ startActivity(new Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)); }
                    catch(Exception e){ Ui.notice(this,"已保存到下载文件夹："+name); }
                }else load(u);
            }));
            sub.add(new Ui.MenuItem(0,"删除这一条",true,()->{
                sp().edit().putString(key,
                    removeByUrl375(jsonArr(key),u).toString()).apply();
                Ui.notice(this,"已删除");
                showList(title,key);
            }));
            items.add(Ui.MenuItem.sub(0,name,sub));}
        if(items.isEmpty())items.add(Ui.MenuItem.disabled(0,"暂无",null));
        else items.add(new Ui.MenuItem(0,"清空"+title,true,
            ()->{sp().edit().remove(key).apply(); Ui.notice(this,"已清空");}));
        Ui.showMenu(this,addr,title,items,false);
    }
    private void download(String url,String cd,String mime,WebView origin){
        if(url==null||url.startsWith("blob:")||url.startsWith("data:")){
            Ui.notice(this,"这类下载暂不支持"); return; }
        try{ String name=URLUtil.guessFileName(url,cd,mime);
            DownloadManager.Request r=new DownloadManager.Request(Uri.parse(url));
            r.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            r.setDestinationInExternalPublicDir(android.os.Environment.DIRECTORY_DOWNLOADS,name);
            // vc364: incognito downloads must not carry the
            // cookie jar or land in the downloads list.
            // vc365 batch5: judge by the tab that started the
            // download, not whichever tab is current now -- a
            // background incognito tab's download used to get
            // cookies + a downloads-list entry when a normal
            // tab was in front (and vice versa).
            boolean incogTab=origin!=null&&TAB_INCOGNITO.contains(origin);
            if(!incogTab){
                String cookie=CookieManager.getInstance().getCookie(url);
                if(cookie!=null)r.addRequestHeader("Cookie",cookie);
            }
            ((DownloadManager)getSystemService(DOWNLOAD_SERVICE)).enqueue(r);
            if(!incogTab)putFirst("downloads",url,name,100);
            Ui.notice(this,"开始下载 "+name);
        }catch(Exception e){ Ui.notice(this,"下载失败"); }
    }
    private String freshUrl(){
        WebView w=cur(); if(w==null||homeShowing)return "";
        String u=w.getUrl();
        return (u==null||u.startsWith("data:"))?"":u;
    }
    private void showMenu(View anchor){
        WebView w=cur(); String url=(w==null||homeShowing)?"":w.getUrl();
        if(url==null||url.startsWith("data:"))url="";
        final String curUrl=url;
        List<Ui.MenuItem> items=new ArrayList<>();
        items.add(new Ui.MenuItem(0,"添加书签",()->{
            String u=freshUrl();
            if(u.isEmpty()){Ui.notice(this,"主页不能加书签");return;}
            WebView cw=cur();
            putFirst("bookmarks",u,cw==null?null:cw.getTitle(),200);
            Ui.notice(this,"已加书签 "+u); }));
        items.add(new Ui.MenuItem(0,"书签",()->showList("书签","bookmarks")));
        items.add(new Ui.MenuItem(0,"历史记录",()->showList("历史记录","history")));
        items.add(new Ui.MenuItem(0,"下载管理",()->showList("下载管理","downloads")));
        items.add(new Ui.MenuItem(0,"页内查找",this::openFind));
        items.add(new Ui.MenuItem(0,desktop?"手机模式":"桌面模式",()->{
            desktop=!desktop;
            for(WebView t:TABS)t.getSettings().setUserAgentString(
                desktop?DESKTOP_UA:TAB_MOBILE_UA.get(t));
            if(w!=null&&!homeShowing)w.reload();
            Ui.notice(this,desktop?"桌面模式":"手机模式"); }));
        items.add(new Ui.MenuItem(0,incognito?"退出无痕":"无痕模式",()->{
            incognito=!incognito;
            // Per-tab from vc364: the mode decides how NEW tabs
            // behave; already-open tabs keep their own nature.
            applyCookiePolicy();
            refreshChrome();
            if(homeShowing)showHome();
            Ui.notice(this,incognito
                ?"无痕模式已开，新标签不记历史"
                :"无痕模式已关（已开的无痕标签仍不记录）"); }));
        items.add(new Ui.MenuItem(0,"复制链接",()->{
            String u=freshUrl();
            if(u.isEmpty()){Ui.notice(this,"当前没有链接");return;}
            ((ClipboardManager)getSystemService(CLIPBOARD_SERVICE))
                .setPrimaryClip(ClipData.newPlainText("url",u));
            Ui.notice(this,"已复制 "+u); }));
        items.add(new Ui.MenuItem(0,"分享",()->{
            String u=freshUrl();
            if(u.isEmpty()){Ui.notice(this,"当前没有链接");return;}
            Intent i=new Intent(Intent.ACTION_SEND); i.setType("text/plain");
            i.putExtra(Intent.EXTRA_TEXT,u);
            try{startActivity(Intent.createChooser(i,"分享"));}
            catch(Exception e){Ui.notice(this,"没有应用能分享");} }));
        items.add(new Ui.MenuItem(0,"切换配置",()->{
            JSONArray a=FingerprintStore.list(this); List<Ui.MenuItem> sub=new ArrayList<>();
            for(int i=0;i<a.length();i++){JSONObject p=a.optJSONObject(i); if(p==null)continue;
                String mark=profileId(p).equals(profileId(profile))?"✓ ":"";
                sub.add(new Ui.MenuItem(0,mark+p.optString("name"),()->{
                    profile=p; switchCookies(p);
                    String u=freshUrl(); newTab(u.isEmpty()?null:u); }));}
            if(sub.isEmpty())sub.add(Ui.MenuItem.disabled(0,"暂无配置，先去浏览器页新建",null));
            Ui.showMenu(this,anchor,"浏览器配置",sub,false); }));
        // 主页/刷新 live on the bottom bar only (one main entry
        // per function); 停止 has no bottom-bar twin, stays here.
        items.add(new Ui.MenuItem(0,"停止",()->{WebView cw=cur();
            if(cw!=null)cw.stopLoading();}));
        String title=(profile==null?"浏览器":profile.optString("name"))
            +(incognito?" · 无痕":"")+(desktop?" · 桌面":"");
        Ui.showMenu(this,anchor,title,items,false);
    }
    /** Clear the shared jar, then restore only p's cookies.
     *  removeAllCookies is async: restoring before its
     *  callback could have the clear wipe the cookies just
     *  restored, so the restore runs in the callback. The
     *  current tab's cookies are saved first (cookies set by
     *  XHR after page-finish were never filed). */
    private void switchCookies(JSONObject p){
        String id=profileId(p);
        if(id.equals(jarProfileId))return;
        WebView w=cur();
        if(w!=null&&!TAB_INCOGNITO.contains(w)
                && w.getUrl()!=null)saveCookies(w,w.getUrl());
        jarProfileId=id;
        CookieManager cm=CookieManager.getInstance();
        cm.removeAllCookies(ok->{
            // A faster second switch superseded this one.
            if(!id.equals(jarProfileId))return;
            restoreCookies(p); cm.flush();
        });
    }
    private void restoreCookies(JSONObject p){
        if(p==null)return;
        try{ File f=FingerprintStore.storageFile(this,p.optString("id"));
            if(f.isFile()){ JSONObject ss=new JSONObject(FingerprintStore.read(f));
                JSONArray arr=ss.optJSONArray("cookies");
                if(arr!=null)for(int i=0;i<arr.length();i++){ JSONObject k=arr.optJSONObject(i);
                    if(k!=null)CookieManager.getInstance().setCookie(
                        "https://"+k.optString("domain").replaceFirst("^\\.","")+"/",
                        k.optString("name")+"="+k.optString("value")+"; Path=/"); } }
        }catch(Exception ignored){}
    }
    private static void saveCookies(WebView web,String url){
        JSONObject p=TAB_PROFILE.get(web);
        BrowserActivity h=host();
        if(p==null||url==null||h==null)return;
        try{ String hostName=new java.net.URL(url).getHost();
            String cookie=CookieManager.getInstance().getCookie(url);
            if(cookie==null)return;
            File f=FingerprintStore.storageFile(h,p.optString("id"));
            JSONObject ss=f.isFile()?new JSONObject(FingerprintStore.read(f)):new JSONObject();
            JSONArray old=ss.optJSONArray("cookies");
            Map<String,JSONObject> byKey=new LinkedHashMap<>();
            if(old!=null)for(int i=0;i<old.length();i++){JSONObject k=old.optJSONObject(i);
                if(k!=null)byKey.put(k.optString("domain")+"|"+k.optString("name"),k);}
            for(String pair:cookie.split(";")){ String[] kv=pair.trim().split("=",2);
                if(kv.length<2)continue; JSONObject k=new JSONObject();
                k.put("name",kv[0]);k.put("value",kv[1]);k.put("domain",hostName);k.put("path","/");
                byKey.put(hostName+"|"+kv[0],k); }
            JSONArray arr=new JSONArray();
            // vc374: keep the newest 200 -- truncating from
            // the front dropped just-saved cookies once the
            // store passed 200 entries.
            java.util.List<JSONObject> vals374 =
                    new ArrayList<>(byKey.values());
            for(int i374=Math.max(0,vals374.size()-200);
                    i374<vals374.size();i374++) arr.put(vals374.get(i374));
            ss.put("cookies",arr);
            FingerprintStore.write(f,ss.toString()); CookieManager.getInstance().flush();
        }catch(Exception ignored){}
    }
    @Override public void onBackPressed(){
        if(findBar.getVisibility()==View.VISIBLE){closeFind();return;}
        WebView w=cur();
        if(homeShowing&&w!=null&&w.getUrl()!=null){homeShowing=false;showCur();return;}
        if(w!=null&&w.canGoBack()){w.goBack();refreshChrome();}
        else super.onBackPressed();
    }
    @Override protected void onResume(){ super.onResume(); hostRef=new WeakReference<>(this);
        WebView w=cur(); if(w!=null)w.onResume(); refreshChrome(); }
    @Override protected void onPause(){ WebView w=cur(); if(w!=null)w.onPause(); super.onPause(); }
    @Override protected void onDestroy(){
        if(host()==this)hostRef=null;
        holder.removeAllViews(); super.onDestroy(); }
}
