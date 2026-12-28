package com.yuez.yupy;
import android.content.Context;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Fingerprint profiles shared by UI (main process) and
 *  pynova_browser (run process) via files/fingerprint/. */
public final class FingerprintStore {
    private FingerprintStore(){}
    public static File dir(Context c){ File d=new File(c.getFilesDir(),"fingerprint"); d.mkdirs(); return d; }
    public static JSONArray list(Context c){
        try{ File f=new File(dir(c),"profiles.json"); if(!f.isFile()) return new JSONArray();
            return new JSONArray(read(f)); }catch(Exception e){ return new JSONArray(); }
    }
    public static void save(Context c, JSONArray a){
        try{ write(new File(dir(c),"profiles.json"), a.toString()); }catch(Exception ignored){}
    }
    public static JSONObject find(Context c,String id){
        JSONArray a=list(c); for(int i=0;i<a.length();i++){ JSONObject o=a.optJSONObject(i);
            if(o!=null && (id.equals(o.optString("id"))||id.equals(o.optString("name")))) return o; } return null;
    }
    static String read(File f)throws Exception{ ByteArrayOutputStream b=new ByteArrayOutputStream();
        // vc396: bounded read -- a corrupt/huge profiles.json
        // used to OOM the browser page on open; list() catches
        // and shows empty instead of dying.
        try(FileInputStream in=new FileInputStream(f)){ byte[] buf=new byte[8192]; int n;
            while((n=in.read(buf))>0){ b.write(buf,0,n);
                if(b.size()>4*1024*1024) throw new java.io.IOException("profiles too large"); } }
        return b.toString("UTF-8"); }
    static void write(File f,String s)throws Exception{ f.getParentFile().mkdirs();
        // Atomic: a process death mid-write used to truncate
        // profiles.json, after which list() silently returned
        // empty and every profile looked deleted.
        File tmp=new File(f.getParentFile(),f.getName()+".tmp-"+System.nanoTime());
        try(FileOutputStream o=new FileOutputStream(tmp)){ o.write(s.getBytes(StandardCharsets.UTF_8)); }
        if(!tmp.renameTo(f)){
            try(FileOutputStream o=new FileOutputStream(f)){ o.write(s.getBytes(StandardCharsets.UTF_8)); }
            finally{ tmp.delete(); }
        } }

    private static final String[][] DEVICES={
        {"SM-S928B","412","915","3.5","8","8"},
        {"23127PN0CC","393","873","2.75","8","12"},
        {"Pixel 8 Pro","412","915","2.625","8","12"},
        {"2201123C","393","873","2.75","8","8"},
        {"SM-A546B","384","854","2.8125","8","8"}};
    private static final String[][] LOCALES={
        {"zh-CN","Asia/Shanghai"},{"zh-TW","Asia/Taipei"},
        {"en-US","America/New_York"},{"en-GB","Europe/London"},
        {"ja-JP","Asia/Tokyo"}};
    private static final String[] GPU={
        "Adreno (TM) 750","Adreno (TM) 730","Mali-G715","Xclipse 940","Adreno (TM) 740"};
    public static JSONObject randomProfile(String name){ return randomProfile(name,0); }
    public static JSONObject randomProfile(String name,long seedIn){
        Random r=seedIn!=0?new Random(seedIn):new Random(); String[] d=DEVICES[r.nextInt(DEVICES.length)];
        String[] l=LOCALES[r.nextInt(LOCALES.length)];
        int chrome=120+r.nextInt(12);
        JSONObject o=new JSONObject();
        try{
            o.put("id",UUID.randomUUID().toString().substring(0,8));
            o.put("name",name==null||name.isEmpty()?"配置"+(1000+r.nextInt(9000)):name);
            o.put("userAgent","Mozilla/5.0 (Linux; Android "+(13+r.nextInt(3))+"; "+d[0]
                +") AppleWebKit/537.36 (KHTML, like Gecko) Chrome/"+chrome
                +".0."+(6000+r.nextInt(900))+"."+(100+r.nextInt(90))+" Mobile Safari/537.36");
            o.put("language",l[0]); o.put("timezone",l[1]);
            o.put("width",Integer.parseInt(d[1])); o.put("height",Integer.parseInt(d[2]));
            o.put("deviceScaleFactor",Double.parseDouble(d[3]));
            o.put("hardwareConcurrency",Integer.parseInt(d[4]));
            o.put("deviceMemory",Integer.parseInt(d[5]));
            o.put("maxTouchPoints",5); o.put("platform","Linux armv8l");
            o.put("webglVendor","Qualcomm"); o.put("webglRenderer",GPU[r.nextInt(GPU.length)]);
            o.put("seed",seedIn!=0?(int)seedIn:r.nextInt(1000000000)); o.put("proxy","");
            o.put("group",""); o.put("note",""); o.put("colorDepth",24);
            o.put("doNotTrack","1"); o.put("networkType","4g");
        }catch(Exception ignored){}
        return o;
    }

    private static String js(String v){
        if(v==null) return "";
        StringBuilder b=new StringBuilder();
        for(int i=0;i<v.length();i++){ char c=v.charAt(i);
            if(c=='\\'||c=='\'') b.append('\\').append(c);
            else if(c<' '||c==0x2028||c==0x2029) b.append(' ');
            else b.append(c); }
        return b.toString();
    }
    /** Validate/clamp an imported profile: known fields only,
     *  ranges clamped, new id assigned by caller. */
    public static JSONObject sanitize(JSONObject in){
        if(in==null) return null;
        JSONObject o=new JSONObject();
        try{
            String name=in.optString("name","").trim();
            o.put("name",name.isEmpty()?"导入配置":
                name.substring(0,Math.min(40,name.length())));
            String ua=in.optString("userAgent","").trim();
            if(ua.length()>300) ua=ua.substring(0,300);
            o.put("userAgent",ua);
            String lang=in.optString("language","zh-CN");
            o.put("language",lang.matches("[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8})*")?lang:"zh-CN");
            String tz=in.optString("timezone","Asia/Shanghai");
            o.put("timezone",tz.matches("[A-Za-z_]+(/[A-Za-z_+-]+)+")?tz:"Asia/Shanghai");
            o.put("width",clamp(in.optInt("width",393),240,1600));
            o.put("height",clamp(in.optInt("height",873),320,2400));
            double dsf=in.optDouble("deviceScaleFactor",2.75);
            o.put("deviceScaleFactor",Math.max(1.0,Math.min(4.0,dsf)));
            o.put("hardwareConcurrency",clamp(in.optInt("hardwareConcurrency",8),1,16));
            o.put("deviceMemory",clamp(in.optInt("deviceMemory",8),1,32));
            o.put("maxTouchPoints",clamp(in.optInt("maxTouchPoints",5),0,10));
            o.put("platform",clip(in.optString("platform","Linux armv8l"),40));
            o.put("webglVendor",clip(in.optString("webglVendor","Qualcomm"),60));
            o.put("webglRenderer",clip(in.optString("webglRenderer","Adreno (TM) 730"),60));
            o.put("seed",in.optInt("seed",new Random().nextInt(1000000000)));
            String proxy=in.optString("proxy","").trim();
            o.put("proxy",proxy.matches("[A-Za-z0-9._-]+:\\d{1,5}")?proxy:"");
            o.put("group",clip(in.optString("group",""),40));
            o.put("note",clip(in.optString("note",""),80));
            int cd=in.optInt("colorDepth",24);
            o.put("colorDepth",(cd==16||cd==24||cd==30||cd==32)?cd:24);
            String dnt=in.optString("doNotTrack","1");
            o.put("doNotTrack",("0".equals(dnt)||"1".equals(dnt))?dnt:"1");
            String nt=in.optString("networkType","4g");
            o.put("networkType",("2g".equals(nt)||"3g".equals(nt)
                ||"4g".equals(nt)||"5g".equals(nt)||"wifi".equals(nt))?nt:"4g");
        }catch(Exception e){ return null; }
        return o;
    }
    private static int clamp(int v,int lo,int hi){
        return Math.max(lo,Math.min(hi,v)); }
    private static String clip(String v,int max){
        if(v==null) return "";
        v=v.trim(); return v.length()>max?v.substring(0,max):v; }
    /** JS injected on page start. Honest limits: TLS/IP unchanged. */
    public static String injection(JSONObject p){
        if(p==null) return "";
        int seed=p.optInt("seed",12345);
        return "(function(){try{var seed="+seed+";"
        +"function rnd(){seed=(seed*1103515245+12345)%2147483648;return seed/2147483648;}"
        +"function def(o,k,v){try{Object.defineProperty(o,k,{get:function(){return v;},configurable:true});}catch(e){}}"
        +"def(navigator,'language','"+js(p.optString("language","zh-CN"))+"');"
        +"def(navigator,'languages',['"+js(p.optString("language","zh-CN"))+"']);"
        +"def(navigator,'hardwareConcurrency',"+p.optInt("hardwareConcurrency",8)+");"
        +"def(navigator,'deviceMemory',"+p.optInt("deviceMemory",8)+");"
        +"def(navigator,'maxTouchPoints',"+p.optInt("maxTouchPoints",5)+");"
        +"def(navigator,'platform','"+js(p.optString("platform","Linux armv8l"))+"');"
        +"def(navigator,'webdriver',false);"
        +"def(screen,'width',"+p.optInt("width",393)+");def(screen,'height',"+p.optInt("height",873)+");"
        +"def(screen,'availWidth',"+p.optInt("width",393)+");def(screen,'availHeight',"+p.optInt("height",873)+");"
        +"def(window,'devicePixelRatio',"+p.optDouble("deviceScaleFactor",2.75)+");"
        +"try{var tz='"+js(p.optString("timezone","Asia/Shanghai"))+"';var of=Intl.DateTimeFormat;"
        +"Intl.DateTimeFormat=function(l,o){o=o||{};if(!o.timeZone)o.timeZone=tz;return new of(l,o);};"
        +"Intl.DateTimeFormat.prototype=of.prototype;Intl.DateTimeFormat.supportedLocalesOf=of.supportedLocalesOf;}catch(e){}"
        // Canvas noise (seeded, stable per profile)
        +"try{var ot=HTMLCanvasElement.prototype.toDataURL;"
        +"HTMLCanvasElement.prototype.toDataURL=function(){try{var c=this.getContext('2d');"
        +"if(c){var s=seed;for(var i=0;i<8;i++){s=(s*1103515245+12345)%2147483648;"
        +"c.fillStyle='rgba('+(s%255)+','+((s>>8)%255)+','+((s>>16)%255)+',0.01)';"
        +"c.fillRect(s%Math.max(1,this.width),s%Math.max(1,this.height),1,1);}}}catch(e){}"
        +"return ot.apply(this,arguments);};}catch(e){}"
        // WebGL vendor/renderer
        +"try{var gp=WebGLRenderingContext.prototype.getParameter;"
        +"WebGLRenderingContext.prototype.getParameter=function(n){"
        +"if(n===37445)return '"+js(p.optString("webglVendor","Qualcomm"))+"';"
        +"if(n===37446)return '"+js(p.optString("webglRenderer","Adreno (TM) 730"))+"';"
        +"return gp.call(this,n);};"
        +"if(window.WebGL2RenderingContext){var gp2=WebGL2RenderingContext.prototype.getParameter;"
        +"WebGL2RenderingContext.prototype.getParameter=function(n){"
        +"if(n===37445)return '"+js(p.optString("webglVendor","Qualcomm"))+"';"
        +"if(n===37446)return '"+js(p.optString("webglRenderer","Adreno (TM) 730"))+"';"
        +"return gp2.call(this,n);};}}catch(e){}"
        // Audio noise
        +"try{if(window.AudioBuffer){var og=AudioBuffer.prototype.getChannelData;"
        +"AudioBuffer.prototype.getChannelData=function(ch){var d=og.call(this,ch);"
        +"try{for(var i=0;i<d.length;i+=100)d[i]+= (rnd()-0.5)*1e-7;}catch(e){} return d;};}}catch(e){}"
        +"def(screen,'colorDepth',"+p.optInt("colorDepth",24)+");def(screen,'pixelDepth',"+p.optInt("colorDepth",24)+");"
        +"def(navigator,'doNotTrack','"+js(p.optString("doNotTrack","1"))+"');"
        +"try{def(navigator,'connection',{effectiveType:'"+js(p.optString("networkType","4g"))+"',rtt:50,downlink:10,saveData:false});}catch(e){}"
        +"try{navigator.getBattery=function(){return Promise.resolve({charging:true,level:0.85,chargingTime:0,dischargingTime:Infinity,addEventListener:function(){}});};}catch(e){}"
        +"try{if(navigator.mediaDevices)navigator.mediaDevices.enumerateDevices=function(){return Promise.resolve([{kind:'audioinput',label:'',deviceId:'default',groupId:'g1'},{kind:'videoinput',label:'',deviceId:'cam1',groupId:'g2'}]);};}catch(e){}"
        +"try{if(navigator.permissions)navigator.permissions.query=function(q){return Promise.resolve({state:'prompt',name:q&&q.name,addEventListener:function(){}});};}catch(e){}"
        // WebRTC leak guard: drop host candidates
        +"try{if(window.RTCPeerConnection){var OR=window.RTCPeerConnection;"
        +"window.RTCPeerConnection=function(c){if(c&&c.iceServers)c.iceServers=[];return new OR(c);};"
        +"window.RTCPeerConnection.prototype=OR.prototype;}}catch(e){}"
        +"try{def(navigator,'plugins',[]);def(navigator,'mimeTypes',[]);}catch(e){}"
        +"try{def(document,'fonts',document.fonts);}catch(e){}"
        +"}catch(e){}})();";
    }
    /** 自洽校验：UA/平台/WebGL/分辨率矛盾列表，空=自洽。 */
    public static java.util.List<String> consistency(JSONObject p){
        java.util.List<String> out=new ArrayList<>(); if(p==null)return out;
        String ua=p.optString("userAgent");
        if(!ua.contains("Android"))out.add("UA 不是安卓");
        if(ua.contains("SM-")&&p.optString("webglRenderer").contains("Mali"))out.add("三星机型配 Mali 显卡矛盾");
        if(ua.contains("Pixel")&&!p.optString("webglRenderer").contains("Mali"))out.add("Pixel 应为 Mali 显卡");
        if(p.optInt("width")>p.optInt("height"))out.add("分辨率宽大于高（手机应竖屏）");
        if(p.optString("language").startsWith("zh")&&!p.optString("timezone").contains("Shanghai")
            &&!p.optString("timezone").contains("Taipei"))out.add("中文语言配非中文时区");
        if(p.optInt("hardwareConcurrency")<2||p.optInt("hardwareConcurrency")>16)out.add("CPU 核数异常");
        return out;
    }
    public static File storageFile(Context c,String profileId){
        return new File(dir(c),"storage-"+profileId.replaceAll("[^A-Za-z0-9_-]","_")+".json");
    }
}
