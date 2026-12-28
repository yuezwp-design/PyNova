package com.yuez.yupy;
import android.content.Context;
import android.graphics.*;
import android.graphics.pdf.PdfDocument;
import android.os.*;
import android.view.MotionEvent;
import android.view.View;
import android.webkit.*;
import org.json.*;
import java.io.*;
import java.net.URL;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

/** Headless WebView engine for pynova_browser (playwright-style).
 *  Runs in :run process; Python calls static methods via Chaquopy.
 *  All WebView work posts to main looper; callers block on latches.
 *  Limits: system WebView kernel, TLS/IP fingerprint unchanged. */
public final class BrowserBridge {
    // Only ever the application context (init), never an Activity.
    @android.annotation.SuppressLint("StaticFieldLeak")
    private static Context ctx;
    private static final Handler main=new Handler(Looper.getMainLooper());
    private static final Map<String,Ctx> contexts=new ConcurrentHashMap<>();
    private static final Map<String,Page> pages=new ConcurrentHashMap<>();
    private BrowserBridge(){}
    public static void init(Context c){ ctx=c.getApplicationContext(); }

    static final class Ctx{ String id; JSONObject opts; JSONObject profile; String downloadDir=""; }
    static final class Route{ String pattern,action,body,ctype; int status; }
    static final class Page{ String id,ctxId; WebView web; volatile CountDownLatch loadLatch;
        volatile String loadError=""; final List<Route> routes=new CopyOnWriteArrayList<>();
        volatile String lastDownload=""; volatile String url="",title="";
        // Navigation tracking (vc354): url used to update only in
        // onPageFinished, so SPA pushState never showed in page.url
        // and a click that triggered a slow POST->302 navigation
        // returned before the new URL existed. navGen/loading let
        // Python click() wait for the navigation like Playwright.
        volatile boolean loading=false; volatile int navGen=0;
        // pynova_browser playwright-compat: response events +
        // callback routes. Events queue for the Python thread to
        // pump; route requests block the intercept thread on a
        // latch until Python submits fulfill/abort/continue.
        volatile boolean captureResponses=false;
        volatile int mainStatus=0;
        final ConcurrentLinkedQueue<String> events=new ConcurrentLinkedQueue<>();
        final List<String[]> callbackRoutes=new CopyOnWriteArrayList<>(); }
    static final class RouteReq{ String id,pageId,url,method,headersJson;
        final CountDownLatch latch=new CountDownLatch(1);
        volatile String decision=""; }
    private static final Map<String,RouteReq> routeReqs=new ConcurrentHashMap<>();

    private static String err(String m){ JSONObject o=new JSONObject();
        try{o.put("error",m);}catch(Exception ignored){} return o.toString(); }
    private static void onMain(Runnable r){ if(Looper.myLooper()==Looper.getMainLooper()) r.run(); else main.post(r); }

    public static String createContext(String optsJson){
        // vc377: cap live contexts/pages; each page holds a
        // WebView, unbounded creation OOMs the app.
        if(contexts.size()>=16)return err("浏览器 context 已达上限 16，先 close_context 释放");
        try{ Ctx c=new Ctx(); c.id=UUID.randomUUID().toString().substring(0,8);
            c.opts=new JSONObject(optsJson==null?"{}":optsJson);
            String prof=c.opts.optString("profile","");
            if(!prof.isEmpty()&&ctx!=null){ c.profile=FingerprintStore.find(ctx,prof);
                if(c.profile==null)return err("浏览器配置不存在: "+prof
                    +"（先在抽屉「浏览器」新建，或用 list_profiles() 看已有配置）"); }
            if(c.profile==null&&c.opts.has("fingerprint")) c.profile=c.opts.optJSONObject("fingerprint");
            contexts.put(c.id,c);
            // restore storage_state cookies
            JSONObject ss=c.opts.optJSONObject("storage_state");
            if(ss==null&&c.profile!=null&&ctx!=null){
                File f=FingerprintStore.storageFile(ctx,c.profile.optString("id"));
                if(f.isFile()) ss=new JSONObject(FingerprintStore.read(f));
            }
            if(ss!=null) applyCookies(ss);
            JSONObject o=new JSONObject(); o.put("id",c.id);
            if(c.profile!=null)o.put("profile",c.profile);
            return o.toString();
        }catch(Exception e){ return err(String.valueOf(e)); }
    }
    private static void applyCookies(JSONObject ss){
        JSONArray arr=ss.optJSONArray("cookies"); if(arr==null)return;
        CookieManager cm=CookieManager.getInstance(); cm.setAcceptCookie(true);
        for(int i=0;i<arr.length();i++){ JSONObject k=arr.optJSONObject(i); if(k==null)continue;
            String url="https://"+k.optString("domain","").replaceFirst("^\\.","")+"/";
            cm.setCookie(url,k.optString("name")+"="+k.optString("value")+"; Path="+k.optString("path","/")); }
        cm.flush();
    }
    public static String newPage(String ctxId){
        if(pages.size()>=32)return err("浏览器 page 已达上限 32，先 close_page 释放"); // vc377
        Ctx c=contexts.get(ctxId); if(c==null)return err("context 不存在");
        Page p=new Page(); p.id=UUID.randomUUID().toString().substring(0,8); p.ctxId=ctxId;
        CountDownLatch latch=new CountDownLatch(1);
        onMain(()->{ try{
            p.web=new WebView(ctx);
            int w=1080,h=1920;
            if(c.profile!=null){ double dsf=c.profile.optDouble("deviceScaleFactor",2.75);
                w=(int)(c.profile.optInt("width",393)*dsf); h=(int)(c.profile.optInt("height",873)*dsf); }
            JSONObject vp=c.opts.optJSONObject("viewport");
            if(vp!=null){ w=vp.optInt("width",w); h=vp.optInt("height",h); }
            p.web.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),
                          View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.EXACTLY));
            p.web.layout(0,0,w,h);
            WebSettings s=p.web.getSettings();
            s.setJavaScriptEnabled(true); s.setDomStorageEnabled(true);
            s.setAllowFileAccess(false); s.setAllowContentAccess(false);
            s.setLoadWithOverviewMode(true); s.setUseWideViewPort(true);
            s.setMediaPlaybackRequiresUserGesture(false);
            String ua=c.opts.optString("user_agent","");
            if(ua.isEmpty()&&c.profile!=null)ua=c.profile.optString("userAgent","");
            if(!ua.isEmpty())s.setUserAgentString(ua);
            CookieManager.getInstance().setAcceptCookie(true);
            CookieManager.getInstance().setAcceptThirdPartyCookies(p.web,true);
            p.web.setWebViewClient(new WebViewClient(){
                @Override public void onPageStarted(WebView v,String url,Bitmap f){
                    if(url!=null&&!url.isEmpty())p.url=url;
                    p.loading=true; p.navGen++;
                    if(c.profile!=null)v.evaluateJavascript(FingerprintStore.injection(c.profile),null);
                }
                @Override public void doUpdateVisitedHistory(WebView v,String url,boolean isReload){
                    // SPA history.pushState/replaceState and hash
                    // changes land here, never in onPageFinished.
                    if(url!=null&&!url.isEmpty()&&!url.equals(p.url)){ p.url=url; p.navGen++; }
                }
                @Override public void onPageFinished(WebView v,String url){
                    if(url!=null&&!url.isEmpty())p.url=url;
                    String live=v.getUrl(); if(live!=null&&!live.isEmpty())p.url=live;
                    p.loading=false;
                    p.title=v.getTitle()==null?"":v.getTitle();
                    if(c.profile!=null)v.evaluateJavascript(FingerprintStore.injection(c.profile),null);
                    CountDownLatch l=p.loadLatch; if(l!=null)l.countDown();
                }
                @Override public void onReceivedError(WebView v,WebResourceRequest req,WebResourceError e){
                    if(req.isForMainFrame()){ p.loading=false; p.loadError=e.getDescription().toString();
                        CountDownLatch l=p.loadLatch; if(l!=null)l.countDown(); }
                }
                @Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest req){
                    String url=req.getUrl().toString();
                    String path=req.getUrl().getPath(); if(path==null)path="";
                    String low=path.toLowerCase(Locale.ROOT);
                    for(String ext:new String[]{".zip",".apk",".pdf",".tar",".gz",".tgz",".7z",".rar",".whl",".mp3",".mp4",".doc",".docx",".xls",".xlsx",".ppt",".pptx",".bin",".exe",".dmg"}){
                        if(low.endsWith(ext)){ download(c,p,url,null,null); return true; }
                    }
                    if(req.isForMainFrame()&&!url.isEmpty())p.url=url;
                    return false;
                }
                @Override public WebResourceResponse shouldInterceptRequest(WebView v,WebResourceRequest req){
                    String url=req.getUrl().toString();
                    if(req.isForMainFrame()){ p.loading=true; p.navGen++; }
                    for(String[] cr:p.callbackRoutes){ if(match(cr[1],url)){
                        WebResourceResponse decided=dispatchCallbackRoute(p,req,cr[0]);
                        if(decided!=null)return decided;
                        break; // continue_ falls through to capture/normal
                    }}
                    for(Route r:p.routes){ if(match(r.pattern,url)){
                        if("abort".equals(r.action)){
                            recordEvent(p,url,403,req.getMethod());
                            return new WebResourceResponse("text/plain","utf-8",403,"Blocked",null,
                                new ByteArrayInputStream(new byte[0]));
                        }
                        if("fulfill".equals(r.action)){
                            recordEvent(p,url,r.status,req.getMethod());
                            Map<String,String> dh=new HashMap<>();
                            dh.put("Access-Control-Allow-Origin","*");
                            return new WebResourceResponse(r.ctype,"utf-8",r.status,"OK",dh,
                                new ByteArrayInputStream(r.body.getBytes(StandardCharsets.UTF_8)));
                        }
                    }}
                    if(p.captureResponses&&"GET".equalsIgnoreCase(req.getMethod())
                            &&(url.startsWith("http://")||url.startsWith("https://"))){
                        WebResourceResponse fetched=fetchForCapture(p,req);
                        if(fetched!=null)return fetched;
                    }
                    return null;
                }
                @Override public void onReceivedHttpError(WebView v,WebResourceRequest req,WebResourceResponse resp){
                    recordEvent(p,req.getUrl().toString(),resp.getStatusCode(),req.getMethod());
                }
            });
            p.web.setDownloadListener((url,ua2,cd,mime,len)->download(c,p,url,cd,mime));
            pages.put(p.id,p);
        }catch(Exception e){ p.loadError=String.valueOf(e);} latch.countDown(); });
        try{latch.await(10,TimeUnit.SECONDS);}catch(Exception ignored){}
        if(p.web==null)return err("WebView 创建失败 "+p.loadError);
        JSONObject o=new JSONObject(); try{o.put("id",p.id);}catch(Exception ignored){}
        return o.toString();
    }
    private static boolean match(String pat,String url){
        if(pat==null||pat.isEmpty()||pat.equals("**/*")||pat.equals("*"))return true;
        String core=pat.replace("**/","").replace("**","").replace("*","");
        return core.isEmpty()||url.contains(core);
    }
    private static void download(Ctx c,Page p,String url,String cd,String mime){
        new Thread(()->{ try{
            String name="download.bin";
            if(cd!=null&&cd.contains("filename="))name=cd.split("filename=")[1].replaceAll("[\"; ]","");
            else { String path=new URL(url).getPath(); if(path.contains("/"))name=path.substring(path.lastIndexOf('/')+1); }
            name=new File(name).getName();
            if(name.isEmpty()||name.equals(".")||name.equals(".."))name="download.bin";
            File dir=new File(c.downloadDir.isEmpty()?ctx.getFilesDir().getAbsolutePath():c.downloadDir);
            dir.mkdirs(); File out=new File(dir,name);
            HttpURLConnection conn=(HttpURLConnection)new URL(url).openConnection();
            conn.setConnectTimeout(30000); conn.setReadTimeout(60000); // vc377
            String cookie=CookieManager.getInstance().getCookie(url);
            if(cookie!=null)conn.setRequestProperty("Cookie",cookie);
            try(InputStream in=conn.getInputStream();FileOutputStream fos=new FileOutputStream(out)){
                byte[] buf=new byte[8192]; int n; long total=0;
                while((n=in.read(buf))>0){ total+=n;
                    // vc377: 512MB cap, partial file removed.
                    if(total>512L*1024*1024){ fos.close(); out.delete();
                        throw new java.io.IOException("下载超过 512MB 上限，已取消"); }
                    fos.write(buf,0,n); } }
            p.lastDownload=out.getAbsolutePath();
        }catch(Exception e){ p.lastDownload="ERROR:"+e; } }).start();
    }
    public static String gotoUrl(String pageId,String url,int timeoutMs){
        Page p=pages.get(pageId); if(p==null)return err("page 不存在");
        p.loadError=""; p.loadLatch=new CountDownLatch(1);
        String low=url.toLowerCase(Locale.ROOT).split("\\?")[0];
        for(String ext:new String[]{".zip",".apk",".pdf",".tar",".gz",".tgz",".7z",".rar",".whl",".mp3",".mp4",".doc",".docx",".xls",".xlsx",".ppt",".pptx",".bin",".exe",".dmg"}){
            if(low.endsWith(ext)){ Ctx c=contexts.get(p.ctxId); if(c!=null)download(c,p,url,null,null);
                JSONObject o=new JSONObject(); try{o.put("ok",true);o.put("url",url);}catch(Exception ignored){}
                return o.toString(); }
        }
        onMain(()->p.web.loadUrl(url));
        boolean ok=false; try{ok=p.loadLatch.await(timeoutMs,TimeUnit.MILLISECONDS);}catch(Exception ignored){}
        JSONObject o=new JSONObject();
        try{ o.put("ok",ok&&p.loadError.isEmpty()); o.put("url",p.url);
             o.put("title",p.title); if(!p.loadError.isEmpty())o.put("error",p.loadError);
             if(!ok)o.put("error","timeout"); }catch(Exception ignored){}
        return o.toString();
    }
    public static String evaluate(String pageId,String js,int timeoutMs){
        Page p=pages.get(pageId); if(p==null)return err("page 不存在");
        String[] box=new String[1]; CountDownLatch latch=new CountDownLatch(1);
        String wrapped="(function(){try{var r=(function(){return ("+js+");})();"
            +"return JSON.stringify({ok:true,value:(r===undefined?null:r)});}"
            +"catch(e){return JSON.stringify({ok:false,error:String(e)});}})()";
        onMain(()->p.web.evaluateJavascript(wrapped,v->{ box[0]=v; latch.countDown(); }));
        try{latch.await(timeoutMs,TimeUnit.MILLISECONDS);}catch(Exception ignored){}
        if(box[0]==null)return err("evaluate timeout");
        try{ String inner=new JSONArray("["+box[0]+"]").getString(0); return inner; }
        catch(Exception e){ return err("evaluate 结果解析失败 "+box[0]); }
    }
    public static String screenshot(String pageId,String path,boolean full){
        Page p=pages.get(pageId); if(p==null)return err("page 不存在");
        String[] box=new String[1]; CountDownLatch latch=new CountDownLatch(1);
        onMain(()->{ try{
            int w=p.web.getWidth(), h=p.web.getHeight(); int origH=h;
            if(full){ float scale=p.web.getScale(); if(scale<=0)scale=1;
                h=Math.min(12000,Math.max(h,(int)(p.web.getContentHeight()*scale))); }
            Bitmap bmp=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
            Canvas canvas=new Canvas(bmp); canvas.drawColor(Color.WHITE);
            if(full&&h>p.web.getHeight()){ p.web.measure(
                View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.EXACTLY));
                p.web.layout(0,0,w,h); }
            p.web.draw(canvas);
            if(full&&h>origH){ p.web.measure(
                View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(origH,View.MeasureSpec.EXACTLY));
                p.web.layout(0,0,w,origH); }
            File out=new File(path); if(out.getParentFile()!=null)out.getParentFile().mkdirs();
            try(FileOutputStream fos=new FileOutputStream(out)){ bmp.compress(Bitmap.CompressFormat.PNG,100,fos); }
            box[0]="ok:"+w+"x"+h;
        }catch(Exception e){ box[0]="ERROR:"+e; } latch.countDown(); });
        try{latch.await(15,TimeUnit.SECONDS);}catch(Exception ignored){}
        return box[0]==null?err("screenshot timeout"):box[0].startsWith("ERROR")?err(box[0]):"{\"ok\":true}";
    }
    public static String pdf(String pageId,String path){
        // Screenshot-based PDF (WebView print adapter needs UI); honest equivalent.
        String tmp=path+".png"; String r=screenshot(pageId,tmp,true);
        if(r.contains("error"))return r;
        try{ Bitmap bmp=BitmapFactory.decodeFile(tmp);
            PdfDocument doc=new PdfDocument();
            PdfDocument.PageInfo info=new PdfDocument.PageInfo.Builder(bmp.getWidth(),bmp.getHeight(),1).create();
            PdfDocument.Page pg=doc.startPage(info); pg.getCanvas().drawBitmap(bmp,0,0,null);
            doc.finishPage(pg);
            File out=new File(path); if(out.getParentFile()!=null)out.getParentFile().mkdirs();
            try(FileOutputStream fos=new FileOutputStream(out)){ doc.writeTo(fos); }
            doc.close(); new File(tmp).delete(); return "{\"ok\":true}";
        }catch(Exception e){ return err(String.valueOf(e)); }
    }
    public static String addRoute(String pageId,String pattern,String action,String body,String ctype,int status){
        Page p=pages.get(pageId); if(p==null)return err("page 不存在");
        Route r=new Route(); r.pattern=pattern;r.action=action;r.body=body==null?"":body;
        r.ctype=ctype==null||ctype.isEmpty()?"text/html":ctype;r.status=status<=0?200:status;
        p.routes.add(r); return "{\"ok\":true}";
    }
    public static String clearRoutes(String pageId){ Page p=pages.get(pageId);
        if(p!=null)p.routes.clear(); return "{\"ok\":true}"; }
    public static String setDownloadDir(String ctxId,String dir){ Ctx c=contexts.get(ctxId);
        if(c!=null)c.downloadDir=dir==null?"":dir; return "{\"ok\":true}"; }
    public static String lastDownload(String pageId){ Page p=pages.get(pageId);
        JSONObject o=new JSONObject(); try{o.put("path",p==null?"":p.lastDownload);}catch(Exception ignored){}
        return o.toString(); }
    public static String storageState(String ctxId){
        Ctx c=contexts.get(ctxId); JSONObject o=new JSONObject(); JSONArray arr=new JSONArray();
        // CookieManager has no enumeration API; capture current page domains.
        Set<String> domains=new HashSet<>();
        for(Page p:pages.values()) if(p.ctxId.equals(ctxId)&&p.url!=null&&!p.url.isEmpty()){
            try{domains.add(new URL(p.url).getHost());}catch(Exception ignored){} }
        for(String d:domains){ String cookie=CookieManager.getInstance().getCookie("https://"+d+"/");
            if(cookie==null)continue;
            for(String pair:cookie.split(";")){ String[] kv=pair.trim().split("=",2);
                if(kv.length<2)continue; JSONObject k=new JSONObject();
                try{k.put("name",kv[0]);k.put("value",kv[1]);k.put("domain",d);k.put("path","/");}catch(Exception ignored){}
                arr.put(k); } }
        try{o.put("cookies",arr);o.put("origins",new JSONArray());}catch(Exception ignored){}
        if(c!=null&&c.profile!=null&&ctx!=null){
            try{FingerprintStore.write(FingerprintStore.storageFile(ctx,c.profile.optString("id")),o.toString());}
            catch(Exception ignored){} }
        return o.toString();
    }
    public static String closePage(String pageId){ Page p=pages.remove(pageId);
        if(p!=null)onMain(()->{try{p.web.stopLoading();p.web.destroy();}catch(Exception ignored){}});
        return "{\"ok\":true}"; }
    public static String closeContext(String ctxId){
        Ctx c=contexts.get(ctxId);
        // storageState needs ctx+pages still registered to find the
        // profile and cookie domains; saving after removal lost them.
        if(c!=null&&c.profile!=null)storageState(ctxId);
        for(Page p:new ArrayList<>(pages.values())) if(p.ctxId.equals(ctxId))closePage(p.id);
        contexts.remove(ctxId);
        CookieManager.getInstance().flush(); return "{\"ok\":true}"; }
    public static String listProfiles(){
        return ctx==null?"[]":FingerprintStore.list(ctx).toString(); }
    public static String pageInfo(String pageId){ Page p=pages.get(pageId);
        // Live getUrl() is the ground truth: it reflects POST
        // redirects and SPA pushState even if a callback was
        // missed. Query it on the main thread (WebView rule).
        if(p!=null&&p.web!=null&&Looper.myLooper()!=Looper.getMainLooper()){
            CountDownLatch latch=new CountDownLatch(1);
            onMain(()->{ try{ String live=p.web.getUrl();
                if(live!=null&&!live.isEmpty())p.url=live;
                String t=p.web.getTitle(); if(t!=null)p.title=t;
            }catch(Exception ignored){} latch.countDown(); });
            try{latch.await(2,TimeUnit.SECONDS);}catch(Exception ignored){}
        }
        JSONObject o=new JSONObject(); try{ o.put("url",p==null?"":p.url);
            o.put("title",p==null?"":p.title);
            o.put("loading",p!=null&&p.loading);
            o.put("navGen",p==null?0:p.navGen); }catch(Exception ignored){}
        return o.toString(); }
    public static String goBack(String pageId){ Page p=pages.get(pageId);
        if(p!=null)onMain(()->{if(p.web.canGoBack())p.web.goBack();}); return "{\"ok\":true}"; }
    public static String goForward(String pageId){ Page p=pages.get(pageId);
        if(p!=null)onMain(()->{if(p.web.canGoForward())p.web.goForward();}); return "{\"ok\":true}"; }
    public static String reload(String pageId){ Page p=pages.get(pageId);
        if(p!=null)onMain(()->p.web.reload()); return "{\"ok\":true}"; }
    public static String setContent(String pageId,String html){
        Page p=pages.get(pageId); if(p==null)return err("page 不存在");
        p.loadLatch=new CountDownLatch(1);
        onMain(()->p.web.loadDataWithBaseURL("https://pynova.local/",html,"text/html","utf-8",null));
        try{p.loadLatch.await(10,TimeUnit.SECONDS);}catch(Exception ignored){}
        return "{\"ok\":true}"; }

    // ---- playwright-compat: events / callback routes / request / mouse ----
    private static void recordEvent(Page p,String url,int status,String method){
        if(!p.captureResponses)return;
        try{ JSONObject o=new JSONObject(); o.put("type","response");
            o.put("url",url); o.put("status",status);
            o.put("method",method==null?"GET":method);
            if(p.events.size()<500)p.events.offer(o.toString());
        }catch(Exception ignored){}
    }
    public static String setCaptureResponses(String pageId,boolean on){
        Page p=pages.get(pageId); if(p!=null)p.captureResponses=on;
        return "{\"ok\":true}"; }
    public static String pollEvents(String pageId){
        Page p=pages.get(pageId); JSONArray arr=new JSONArray();
        if(p!=null){ String e; while((e=p.events.poll())!=null){
            try{arr.put(new JSONObject(e));}catch(Exception ignored){} } }
        return arr.toString(); }
    public static String addCallbackRoute(String pageId,String pattern,String routeId){
        Page p=pages.get(pageId); if(p==null)return err("page 不存在");
        p.callbackRoutes.add(new String[]{routeId,pattern});
        p.captureResponses=true; return "{\"ok\":true}"; }
    public static String clearCallbackRoutes(String pageId){
        Page p=pages.get(pageId); if(p!=null)p.callbackRoutes.clear();
        return "{\"ok\":true}"; }
    public static String pollRouteRequests(String pageId){
        JSONArray arr=new JSONArray();
        for(RouteReq r:routeReqs.values()) if(r.pageId.equals(pageId)){
            try{ JSONObject o=new JSONObject(); o.put("id",r.id);
                o.put("url",r.url); o.put("method",r.method);
                o.put("headers",new JSONObject(r.headersJson));
                arr.put(o); }catch(Exception ignored){} }
        return arr.toString(); }
    public static String submitRouteDecision(String reqId,String decisionJson){
        RouteReq r=routeReqs.get(reqId); if(r==null)return err("route 请求不存在");
        r.decision=decisionJson==null?"{}":decisionJson; r.latch.countDown();
        return "{\"ok\":true}"; }
    private static WebResourceResponse dispatchCallbackRoute(Page p,WebResourceRequest req,String routeId){
        RouteReq r=new RouteReq(); r.id=UUID.randomUUID().toString().substring(0,8);
        r.pageId=p.id; r.url=req.getUrl().toString(); r.method=req.getMethod();
        JSONObject headers=new JSONObject();
        try{ for(Map.Entry<String,String> e:req.getRequestHeaders().entrySet())
            headers.put(e.getKey(),e.getValue()); }catch(Exception ignored){}
        r.headersJson=headers.toString();
        routeReqs.put(r.id,r);
        boolean decided=false;
        try{ decided=r.latch.await(15,TimeUnit.SECONDS); }catch(Exception ignored){}
        routeReqs.remove(r.id);
        if(!decided)return null; // handler never answered: continue
        try{ JSONObject d=new JSONObject(r.decision.isEmpty()?"{}":r.decision);
            String action=d.optString("action","continue");
            if("abort".equals(action)){
                recordEvent(p,r.url,403,r.method);
                return new WebResourceResponse("text/plain","utf-8",403,"Blocked",null,
                    new ByteArrayInputStream(new byte[0])); }
            if("fulfill".equals(action)){
                int status=d.optInt("status",200);
                String body=d.optString("body","");
                String ctype=d.optString("content_type","text/html");
                Map<String,String> rh=new HashMap<>();
                JSONObject hj=d.optJSONObject("headers");
                if(hj!=null){ Iterator<String> it=hj.keys();
                    while(it.hasNext()){ String k=it.next();
                        rh.put(k,hj.optString(k)); } }
                // Cross-origin fetch() rejects a fulfilled
                // response without CORS headers even on 200
                // (vc346 device-found); default allow-all
                // unless handler set its own.
                boolean hasCors=false;
                for(String k:rh.keySet())
                    if(k.equalsIgnoreCase("Access-Control-Allow-Origin"))hasCors=true;
                if(!hasCors)rh.put("Access-Control-Allow-Origin","*");
                recordEvent(p,r.url,status,r.method);
                if(req.isForMainFrame())p.mainStatus=status;
                return new WebResourceResponse(ctype,"utf-8",status,"OK",rh,
                    new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8))); }
        }catch(Exception ignored){}
        return null; // continue_
    }
    private static WebResourceResponse fetchForCapture(Page p,WebResourceRequest req){
        String url=req.getUrl().toString();
        try{
            HttpURLConnection conn=(HttpURLConnection)new URL(url).openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(15000); conn.setReadTimeout(30000);
            for(Map.Entry<String,String> e:req.getRequestHeaders().entrySet()){
                String k=e.getKey().toLowerCase(Locale.ROOT);
                if(k.equals("accept-encoding")||k.equals("host")
                        ||k.equals("content-length"))continue;
                conn.setRequestProperty(e.getKey(),e.getValue()); }
            String cookie=CookieManager.getInstance().getCookie(url);
            if(cookie!=null)conn.setRequestProperty("Cookie",cookie);
            int status=conn.getResponseCode();
            InputStream in=status>=400?conn.getErrorStream():conn.getInputStream();
            ByteArrayOutputStream bos=new ByteArrayOutputStream();
            if(in!=null){ byte[] buf=new byte[16384]; int n;
                while((n=in.read(buf))>0){ bos.write(buf,0,n);
                    if(bos.size()>20*1024*1024)break; } in.close(); }
            String ctype=conn.getContentType();
            String mime="text/html", enc="utf-8";
            if(ctype!=null){ String[] parts=ctype.split(";");
                mime=parts[0].trim();
                for(String part:parts) if(part.trim().startsWith("charset="))
                    enc=part.trim().substring(8); }
            Map<String,String> rh=new HashMap<>();
            for(Map.Entry<String,List<String>> e:conn.getHeaderFields().entrySet()){
                if(e.getKey()==null||e.getValue()==null||e.getValue().isEmpty())continue;
                String k=e.getKey().toLowerCase(Locale.ROOT);
                if(k.equals("content-encoding")||k.equals("content-length")
                        ||k.equals("transfer-encoding"))continue;
                rh.put(e.getKey(),e.getValue().get(0)); }
            recordEvent(p,url,status,req.getMethod());
            if(req.isForMainFrame())p.mainStatus=status;
            String reason=conn.getResponseMessage();
            return new WebResourceResponse(mime,enc,status,
                reason==null||reason.isEmpty()?"OK":reason,rh,
                new ByteArrayInputStream(bos.toByteArray()));
        }catch(Exception e){
            recordEvent(p,url,0,req.getMethod());
            return null; // let WebView try / surface its own error
        }
    }
    public static String startGoto(String pageId,String url){
        Page p=pages.get(pageId); if(p==null)return err("page 不存在");
        p.loadError=""; p.mainStatus=0; p.loadLatch=new CountDownLatch(1);
        String low=url.toLowerCase(Locale.ROOT).split("\\?")[0];
        for(String ext:new String[]{".zip",".apk",".pdf",".tar",".gz",".tgz",".7z",".rar",".whl",".mp3",".mp4",".doc",".docx",".xls",".xlsx",".ppt",".pptx",".bin",".exe",".dmg"}){
            if(low.endsWith(ext)){ Ctx c=contexts.get(p.ctxId);
                if(c!=null)download(c,p,url,null,null);
                p.mainStatus=200; p.loadLatch.countDown();
                return "{\"ok\":true}"; }
        }
        onMain(()->p.web.loadUrl(url));
        return "{\"ok\":true}"; }
    public static String pageSize(String pageId){
        Page p=pages.get(pageId); if(p==null)return err("page 不存在");
        JSONObject o=new JSONObject();
        try{ o.put("width",p.web.getWidth()); o.put("height",p.web.getHeight()); }
        catch(Exception ignored){}
        return o.toString(); }
    public static String gotoState(String pageId){
        Page p=pages.get(pageId); JSONObject o=new JSONObject();
        try{ boolean done=p!=null&&p.loadLatch!=null&&p.loadLatch.getCount()==0;
            o.put("done",done); o.put("ok",done&&p.loadError.isEmpty());
            o.put("url",p==null?"":p.url); o.put("title",p==null?"":p.title);
            o.put("status",p==null?0:p.mainStatus);
            if(p!=null&&!p.loadError.isEmpty())o.put("error",p.loadError);
        }catch(Exception ignored){}
        return o.toString(); }
    public static String apiRequest(String ctxId,String method,String url,
            String headersJson,String body,int timeoutMs){
        try{
            HttpURLConnection conn=(HttpURLConnection)new URL(url).openConnection();
            conn.setRequestMethod(method==null?"GET":method.toUpperCase(Locale.ROOT));
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(Math.max(1000,timeoutMs));
            conn.setReadTimeout(Math.max(1000,timeoutMs));
            JSONObject hj=new JSONObject(headersJson==null?"{}":headersJson);
            Iterator<String> it=hj.keys();
            while(it.hasNext()){ String k=it.next();
                conn.setRequestProperty(k,hj.optString(k)); }
            String cookie=CookieManager.getInstance().getCookie(url);
            if(cookie!=null&&!hj.has("Cookie")&&!hj.has("cookie"))
                conn.setRequestProperty("Cookie",cookie);
            if(body!=null&&!body.isEmpty()
                    &&!"GET".equalsIgnoreCase(method)&&!"HEAD".equalsIgnoreCase(method)){
                conn.setDoOutput(true);
                try(OutputStream os=conn.getOutputStream()){
                    os.write(body.getBytes(StandardCharsets.UTF_8)); } }
            int status=conn.getResponseCode();
            // Persist response cookies back into the WebView jar.
            List<String> setCookies=conn.getHeaderFields().get("Set-Cookie");
            if(setCookies!=null)for(String sc:setCookies)
                CookieManager.getInstance().setCookie(url,sc);
            CookieManager.getInstance().flush();
            InputStream in=status>=400?conn.getErrorStream():conn.getInputStream();
            ByteArrayOutputStream bos=new ByteArrayOutputStream();
            if(in!=null){ byte[] buf=new byte[16384]; int n;
                while((n=in.read(buf))>0){ bos.write(buf,0,n);
                    if(bos.size()>10*1024*1024)break; } in.close(); }
            JSONObject o=new JSONObject(); o.put("status",status);
            o.put("url",conn.getURL().toString());
            o.put("body",new String(bos.toByteArray(),StandardCharsets.UTF_8));
            JSONObject rh=new JSONObject();
            for(Map.Entry<String,List<String>> e:conn.getHeaderFields().entrySet())
                if(e.getKey()!=null&&e.getValue()!=null&&!e.getValue().isEmpty())
                    rh.put(e.getKey().toLowerCase(Locale.ROOT),e.getValue().get(0));
            o.put("headers",rh);
            return o.toString();
        }catch(Exception e){ return err(String.valueOf(e)); }
    }
    public static String clickAt(String pageId,float x,float y){
        Page p=pages.get(pageId); if(p==null)return err("page 不存在");
        CountDownLatch latch=new CountDownLatch(1);
        onMain(()->{ try{
            long t=SystemClock.uptimeMillis();
            MotionEvent down=MotionEvent.obtain(t,t,MotionEvent.ACTION_DOWN,x,y,0);
            MotionEvent up=MotionEvent.obtain(t,t+60,MotionEvent.ACTION_UP,x,y,0);
            p.web.dispatchTouchEvent(down); p.web.dispatchTouchEvent(up);
            down.recycle(); up.recycle();
        }catch(Exception ignored){} latch.countDown(); });
        try{latch.await(5,TimeUnit.SECONDS);}catch(Exception ignored){}
        return "{\"ok\":true}"; }
}
