package dev.kifranei.ampp.media;
import android.app.Activity;
import android.app.Application;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.SurfaceView;
import android.view.TextureView;
import android.widget.VideoView;
import android.widget.ImageView;
import android.graphics.drawable.*;
import android.graphics.RenderEffect;
import android.os.Build;
import java.lang.ref.WeakReference;
import java.lang.reflect.*;
import java.util.*;
/** Artist page GPU fix: log showed 43fps scrolling vs 106fps idle with full-screen BlurTarget,
 * mini/bottom BlurViews and full-screen gradients recompositing every scroll frame.
 * During scroll: pause BlurView blur recomputation (reflective setBlurEnabled if present)
 * and hardware-cache gradient/blur layers; restore after release. Rebound/overscroll is
 * native (also delayed with fix off) and intentionally untouched. Idle visual unchanged. */
final class ArtistGpuFix implements Application.ActivityLifecycleCallbacks, AutoCloseable {
    private final Application app;
    private final Handler main=new Handler(Looper.getMainLooper());
    private WeakReference<Activity> resumed=new WeakReference<>(null);
    private volatile boolean closed;
    private boolean frozen;
    private boolean frozenIntro;
    private long lastScrollMs;
    private ViewTreeObserver.OnScrollChangedListener scrollListener;
    private WeakReference<View> rootRef=new WeakReference<>(null);
    private WeakReference<Window> windowRef=new WeakReference<>(null);
    private Window.Callback origCallback;
    private Window.Callback proxyCallback;
    private float downY;
    private final List<Object[]> pausedMedia=new ArrayList<>();
    private final Map<View,RenderEffect> savedEffects=new WeakHashMap<>();
    private final Map<View,Integer> savedLayerTypes=new WeakHashMap<>();
    private final Map<View,Integer> savedVisibility=new WeakHashMap<>();
    private int blurOffCount,hiddenCount;
    private final Set<View> blurOffViews=Collections.newSetFromMap(new WeakHashMap<>());
    private final List<WeakReference<View>> frozenViews=new ArrayList<>();
    private List<View> cachedViews;
    private List<View> cachedMedia;
    private boolean cachedDynamic;
    private View cachedRoot;
    /** 非目标页跳过日志去重器：状态未变化时不重复刷屏。 */
    static final class SkipLogDeduper {
        private String lastKey;

        synchronized boolean shouldLog(String key) {
            if (key == null || key.isEmpty() || key.equals(lastKey)) return false;
            lastKey = key;
            return true;
        }

        synchronized void reset() {
            lastKey = null;
        }
    }

    private final SkipLogDeduper skipLogDeduper = new SkipLogDeduper();
    private long lastFreezeLogMs;
    private long lastGateFailMs;
    private int attachedHash;
    private long cachedFingerprint;
    private long cachedAtMs;
    private final Runnable restore=()->{
        long need=frozenIntro?1200:180;
        if(SystemClock.uptimeMillis()-lastScrollMs>=need) unfreeze();
        else main.postDelayed(this.restore,100);
    }
    ;
    private boolean scrollFixEnabled=true;
    private ArtistGpuFix(Application a){
        app=a;
    }
    private static ArtistGpuFix instance;
    static synchronized ArtistGpuFix install(Application a,boolean scrollFix){
        if(instance!=null&&!instance.closed) return instance;
        ArtistGpuFix f=new ArtistGpuFix(a);
        f.scrollFixEnabled=scrollFix;
        instance=f;
        a.registerActivityLifecycleCallbacks(f);
        // The plugin often loads after the host Activity already resumed, so
        // onActivityResumed never fires for it and the touch proxy was never
        // installed (seen in earlier sessions with 0 freeze / 0 baseline). Attach
        // immediately to the currently resumed Activity if one exists.
        Activity cur=currentActivity();
        if(cur!=null){
            f.resumed=new WeakReference<>(cur);
            f.attach(cur);
        }
        FileLogger.INSTANCE.log("ARTISTGPU","fix installed scrollFix="+scrollFix);
        return f;
    }
    TargetCapabilityInstall status(){
        return new TargetCapabilityInstall.Active("已启用（滑动优化="+scrollFixEnabled+"）");
    }
    public void close(){
        closed=true;
        skipLogDeduper.reset();
        unfreeze();
        main.removeCallbacks(restore);
        detach();
        app.unregisterActivityLifecycleCallbacks(this);
        synchronized (ArtistGpuFix.class) {
            if (instance == this) instance = null;
        }
    }
    public void onActivityResumed(Activity a){
        resumed=new WeakReference<>(a);
        attach(a);
    }
    public void onActivityPaused(Activity a){
        // A different Activity pausing (e.g. a translucent overlay finishing)
        // must not tear down the freeze/touch proxy of the resumed one.
        if(a!=resumed.get()) return;
        unfreeze();
        clearCache();
        detach();
    }
    public void onActivityCreated(Activity a,Bundle b){
    }
    public void onActivityStarted(Activity a){
        resumed=new WeakReference<>(a);
        attach(a);
    }
    public void onActivityStopped(Activity a){
    }
    public void onActivitySaveInstanceState(Activity a,Bundle b){
    }
    public void onActivityDestroyed(Activity a){
    }
    private static Activity currentActivity(){
        try{
            Class<?> at=Class.forName("android.app.ActivityThread");
            Object thread=at.getMethod("currentActivityThread").invoke(null);
            Field mf=at.getDeclaredField("mActivities");
            mf.setAccessible(true);
            Map<?,?> acts=(Map<?,?>)mf.get(thread);
            if(acts==null) return null;
            for(Object rec:acts.values()){
                if(rec==null) continue;
                Field pf=rec.getClass().getDeclaredField("paused");
                pf.setAccessible(true);
                if(pf.getBoolean(rec)) continue;
                Field af=rec.getClass().getDeclaredField("activity");
                af.setAccessible(true);
                Object act=af.get(rec);
                if(act instanceof Activity) return (Activity)act;
            }
        } catch(Throwable ignored){
        }
        return null;
    }
    private void attach(Activity a){
        if(a!=null&&System.identityHashCode(a)==attachedHash&&proxyCallback!=null) return;
        detach();
        clearCache();
        try{
            attachedHash=System.identityHashCode(a);
            View root=a.getWindow().getDecorView();
            rootRef=new WeakReference<>(root);
            scrollListener=()->{
                lastScrollMs=SystemClock.uptimeMillis();
                freeze(root);
                main.removeCallbacks(restore);
                main.postDelayed(restore,180);
            }
            ;
            root.getViewTreeObserver().addOnScrollChangedListener(scrollListener);
            // Compose consumes touches in children, so DecorView OnTouchListener never fires and
            // Compose scrolling does not fire OnScrollChanged. Observe at Window.Callback instead.
            Window w=a.getWindow();
            windowRef=new WeakReference<>(w);
            Window.Callback cb=w.getCallback();
            boolean ours=cb!=null&&Proxy.isProxyClass(cb.getClass())&&Proxy.getInvocationHandler(cb) instanceof TouchHandler;
            if(!ours){
                origCallback=cb;
                proxyCallback=(Window.Callback)Proxy.newProxyInstance( Window.Callback.class.getClassLoader(),new Class<?>[]{
                    Window.Callback.class
                }
                ,new TouchHandler(cb,root));
                w.setCallback(proxyCallback);
            }
            FileLogger.INSTANCE.log("ARTISTGPU","fix attach ok "+a.getClass().getSimpleName());
        } catch(Throwable t){
            FileLogger.INSTANCE.log("ARTISTGPU","fix attach failed: "+t);
        }
    }
    private void detach(){
        try{
            Window w=windowRef.get();
            if(w!=null&&proxyCallback!=null&&w.getCallback()==proxyCallback) w.setCallback(origCallback);
            proxyCallback=null;
            origCallback=null;
            windowRef=new WeakReference<>(null);
        } catch(Throwable ignored){
        }
        try{
            View r=rootRef.get();
            if(r!=null){
                if(scrollListener!=null&&r.getViewTreeObserver().isAlive())r.getViewTreeObserver().removeOnScrollChangedListener(scrollListener);
            }
        } catch(Throwable ignored){
        }
        scrollListener=null;
        rootRef=new WeakReference<>(null);
    }
    private void freeze(View root){
        if(frozen||!scrollFixEnabled) return;
        if(SystemClock.uptimeMillis()-lastGateFailMs<1000) return;
        frozen=true;
        frozenViews.clear();
        savedLayerTypes.clear();
        savedVisibility.clear();
        blurOffCount=0;
        hiddenCount=0;
        // Logs showed freeze/unfreeze cycling ~1/s while scrolling; each cycle
        // re-walked the tree (depth14 + media depth30), toggled layers and wrote a log
        // line -- that churn itself costs frames, esp. on static pages. Cache the view
        // set per root, skip the deep media walk on static pages (blur_target present),
        // throttle freeze logging, and keep small blur bars on HW layers across cycles.
        List<View> out;
        List<View> media;
        boolean dynamic;
        int hw=0;
        // An earlier cache was keyed only by DecorView and only checked
        // isAttachedToWindow. DecorView and the mini/bottom blur bars survive page
        // navigation and Compose recycles header views, so a static page's view set
        // (dyn=0, hw=2) was reused on dynamic pages -- and vice versa -- freezing
        // stale layers while the current page's blur kept recompositing (both lag,
        // dyn always 0 in log). Now every freeze shallow-walks the *current* visible
        // blur layers and fingerprints their identities + blur_target presence +
        // root size; any change (page navigation, rotation, view recycling), an
        // 8s-old cache, or pause/attach invalidates and re-runs the media walk so
        // dynamic detection is re-evaluated for the page actually on screen.
        out=new ArrayList<>();
        walk(root,0,out);
        // Only freeze on artist-like pages (fullscreen blur_target or
        // fullscreen gradients). Global freeze on home/player/landscape caused
        // needless layer churn (116 freezes across non-artist pages in log).
        boolean artistLike=false;
        for(View v:out){
            String id="";
            try{
                id=v.getId()==View.NO_ID?"":v.getResources().getResourceEntryName(v.getId());
            } catch(Throwable ignored){
            }
            if((id.equals("blur_target")||id.equals("top_and_bottom_gradients")) &&v.getWidth()>=root.getWidth()*0.9f&&v.getHeight()>=root.getHeight()*0.5f){
                artistLike=true;
                break;
            }
        }
        // Landscape player also has fullscreen blur_target/gradients
        // plus drawer_blur/top_nav_blur but no bottom_nav_blur; the artist gate
        // false-fired there on queue/lyrics scroll (blurOff=3 hid=1), hiding
        // gradients and switching blur controllers off in the player, which
        // left the background black after MV track switches. Artist/intro
        // pages always have bottom_nav_blur; require it.
        boolean hasBottomNavGate=false;
        for(View v:out){
            try{
                if(v.getResources().getResourceEntryName(v.getId()).equals("bottom_nav_blur")){
                    hasBottomNavGate=true;
                    break;
                }
            } catch(Throwable ignored){
            }
        }
        if(!artistLike||!hasBottomNavGate){
            frozen=false;
            lastGateFailMs=SystemClock.uptimeMillis();
            if(artistLike && skipLogDeduper.shouldLog("player-like:"+out.size())) {
                FileLogger.INSTANCE.log("ARTISTGPU","fix freeze skip player-like no bottom_nav layers="+out.size());
            }
            return;
        }
        skipLogDeduper.reset();
        boolean hasBlurTarget=false,hasGradients=false,hasBottomNav=false,hasMini=false,hasTopNav=false;
        for(View v:out){
            try{
                String id=v.getResources().getResourceEntryName(v.getId());
                if(id.equals("blur_target"))hasBlurTarget=true;
                else if(id.equals("top_and_bottom_gradients"))hasGradients=true;
                else if(id.equals("bottom_nav_blur"))hasBottomNav=true;
                else if(id.equals("mini_player_blur"))hasMini=true;
                else if(id.equals("top_nav_blur"))hasTopNav=true;
            } catch(Throwable ignored){
            }
        }
        // Artist intro/bio sheet (homepage -> artist -> i): log 2026-12-23 22:08
        // shows only blur_target + gradients + bottom_nav_blur (no mini/top bars),
        // media detection intermittent (dyn flips 0/1) and long text flings outlive
        // the 500ms touch-up restore. Treat that structure as dynamic so blurOff +
        // gradient-hide always apply, and keep frozen through momentum (restore
        // runnable waits 1200ms for intro pages).
        boolean introLike=hasBlurTarget&&hasGradients&&hasBottomNav&&!hasMini&&!hasTopNav;
        frozenIntro=introLike;
        long fp=fingerprint(root,out,hasBlurTarget);
        long now0=SystemClock.uptimeMillis();
        boolean cacheOk=cachedRoot==root&&cachedViews!=null&&cachedFingerprint==fp &&now0-cachedAtMs<8000&&cachedMedia!=null;
        if(cacheOk) for(View v:cachedMedia) if(!v.isAttachedToWindow()||v.getVisibility()!=View.VISIBLE){
            cacheOk=false;
            break;
        }
        if(cacheOk){
            media=cachedMedia;
            dynamic=cachedDynamic||introLike;
            cachedViews=out;
        } else{
            media=new ArrayList<>();
            collectMedia(root,0,media);
            dynamic=!media.isEmpty()||!hasBlurTarget||introLike;
            cachedRoot=root;
            cachedViews=out;
            cachedMedia=media;
            cachedDynamic=dynamic;
            cachedFingerprint=fp;
            cachedAtMs=now0;
        }
        // Pausing the dynamic-cover player on scroll and play() on
        // unfreeze restarts/rebuffers it (visible restart stutter). Keep it playing.
        if(!dynamic) pauseMedia(media);
        else pausedMedia.clear();
        for(View v:out){
            try{
                // Never hardware-cache near-fullscreen views (BlurTarget / gradients): the whole
                // static header parallax then redraws one huge texture every scroll frame, which
                // made static-cover artist pages slower. Only small blur bars get a HW layer,
                // and the original layer type is always restored on unfreeze.
                boolean fullscreen=v.getWidth()>=root.getWidth()*0.9f&&v.getHeight()>=root.getHeight()*0.5f;
                // Dynamic header was smoother earlier with fullscreen HW cache, static worse;
                // dynamic now inferred (no blur_target) since Compose exposes no video view.
                String vid="";
                try{
                    vid=v.getId()==View.NO_ID?"":v.getResources().getResourceEntryName(v.getId());
                } catch(Throwable ignored){
                }
                // Earlier logs (dynamic artist, media=1) sat at ~25fps/41ms per
                // frame for whole scrolls. Root suspects, verified in 1635 dex:
                // BlurView has NO setBlurEnabled (obfuscated; only a controller field),
                // so callBlur() never did anything, and HW-caching the fullscreen
                // BlurTarget -- the container holding the whole page -- forced a
                // 1440x3168 offscreen redraw every video/scroll frame. Now: never
                // HW-cache fullscreen, skip BlurTarget entirely, switch the BlurView
                // controller off via its sole boolean setter (setBlurEnabled /
                // setBlurAutoUpdate upstream; either stops per-frame re-blur of the
                // fullscreen target), and hide the fullscreen gradients overlay for
                // the scroll. All restored on unfreeze; static pages unchanged.
                if(vid.equals("blur_target")) continue;
                if(fullscreen){
                    if(dynamic&&vid.equals("top_and_bottom_gradients")&&v.getVisibility()==View.VISIBLE){
                        savedVisibility.put(v,v.getVisibility());
                        v.setVisibility(View.INVISIBLE);
                        hiddenCount++;
                        frozenViews.add(new WeakReference<>(v));
                    }
                    continue;
                }
                savedLayerTypes.put(v,v.getLayerType());
                if(v.getLayerType()!=View.LAYER_TYPE_HARDWARE) v.setLayerType(View.LAYER_TYPE_HARDWARE,null);
                hw++;
                if(dynamic&&callBlurController(v,false)){
                    blurOffCount++;
                    blurOffViews.add(v);
                }
                callBlur(v,false);
                frozenViews.add(new WeakReference<>(v));
            } catch(Throwable ignored){
            }
        }
        if(!cacheOk){
            for(View v:out){
                try{
                    String lid="";
                    try{
                        lid=v.getResources().getResourceEntryName(v.getId());
                    } catch(Throwable ignored){
                    }
                    FileLogger.INSTANCE.log("ARTISTGPU","layer id="+lid+" cls="+v.getClass().getSimpleName()+" "+v.getWidth()+"x"+v.getHeight() );
                } catch(Throwable ignored){
                }
            }
        }
        long nowMs=SystemClock.uptimeMillis();
        if(!cacheOk||nowMs-lastFreezeLogMs>=3000){
            lastFreezeLogMs=nowMs;
            FileLogger.INSTANCE.log("ARTISTGPU","fix freeze layers="+out.size()+" hw="+hw+" dyn="+(dynamic?1:0)+" media="+media.size()+" paused="+pausedMedia.size()+" blurOff="+blurOffCount+" hid="+hiddenCount+" intro="+(introLike?1:0)+" cache="+(cacheOk?"hit":"miss"));
        }
    }
    private long fingerprint(View root,List<View> views,boolean hasBlurTarget){
        long h=1469598103934665603L;
        h=(h^root.getWidth())*1099511628211L;
        h=(h^root.getHeight())*1099511628211L;
        h=(h^(hasBlurTarget?1:0))*1099511628211L;
        for(View v:views){
            h=(h^System.identityHashCode(v))*1099511628211L;
            h=(h^v.getId())*1099511628211L;
        }
        return h;
    }
    private void clearCache(){
        skipLogDeduper.reset();
        cachedRoot=null;
        cachedViews=null;
        cachedMedia=null;
        cachedDynamic=false;
        cachedFingerprint=0;
        cachedAtMs=0;
    }
    private void unfreeze(){
        if(!frozen) return;
        frozen=false;
        resumeMedia();
        for(WeakReference<View> r:frozenViews){
            View v=r.get();
            if(v!=null&&v.isAttachedToWindow()) try{
                Integer vis=savedVisibility.remove(v);
                if(vis!=null&&v.getVisibility()==View.INVISIBLE) v.setVisibility(vis);
                if(blurOffViews.remove(v)) callBlurController(v,true);
                callBlur(v,true);
                if(Build.VERSION.SDK_INT>=31){
                    RenderEffect re=savedEffects.remove(v);
                    if(re!=null)v.setRenderEffect(re);
                }
                Integer lt=savedLayerTypes.remove(v);
                if(lt!=null&&v.getLayerType()!=lt) v.setLayerType(lt,null);
                // No invalidate on near-fullscreen layers: forcing a full redraw mid-rebound
                // spring is itself a hitch. Blur re-enable redraws what it needs.
                if(v.getHeight()<1200) v.invalidate();
            } catch(Throwable ignored){
            }
        }
        savedEffects.clear();
        savedLayerTypes.clear();
        savedVisibility.clear();
        frozenViews.clear();
    }
    private void collectMedia(View v,int depth,List<View> out){
        if(v==null||depth>30||out.size()>=8||v.getVisibility()!=View.VISIBLE)return;
        String cls=v.getClass().getName().toLowerCase(Locale.US);
        boolean media=v instanceof TextureView||v instanceof SurfaceView||v instanceof VideoView ||cls.contains("playerview")||cls.contains("video")||cls.contains("exoplayer");
        if(v instanceof ImageView){
            Drawable d=((ImageView)v).getDrawable();
            if(d instanceof Animatable)media=true;
        }
        if(media&&v.getWidth()>200&&v.getHeight()>100){
            int[] loc=new int[2];
            v.getLocationOnScreen(loc);
            if(loc[1]<1600)out.add(v);
        }
        if(v instanceof ViewGroup){
            ViewGroup g=(ViewGroup)v;
            for(int i=0;i<g.getChildCount();i++)collectMedia(g.getChildAt(i),depth+1,out);
        }
    }
    private void pauseMedia(List<View> media){
        pausedMedia.clear();
        for(View v:media)try{
            if(v instanceof VideoView){
                VideoView vv=(VideoView)v;
                if(vv.isPlaying()){
                    vv.pause();
                    pausedMedia.add(new Object[]{
                        vv,"video"
                    }
                    );
                }
                continue;
            }
            if(v instanceof ImageView){
                Drawable d=((ImageView)v).getDrawable();
                if(d instanceof Animatable&&((Animatable)d).isRunning()){
                    ((Animatable)d).stop();
                    pausedMedia.add(new Object[]{
                        d,"anim"
                    }
                    );
                }
                continue;
            }
            Object player=null;
            try{
                player=v.getClass().getMethod("getPlayer").invoke(v);
            } catch(Throwable ignored){
            }
            Object target=player!=null?player:v;
            boolean playing=false;
            try{
                playing=(Boolean)target.getClass().getMethod("isPlaying").invoke(target);
            } catch(Throwable ignored){
            }
            if(playing){
                target.getClass().getMethod("pause").invoke(target);
                pausedMedia.add(new Object[]{
                    target,"player"
                }
                );
            }
        } catch(Throwable ignored){
        }
    }
    private void resumeMedia(){
        for(Object[] e:pausedMedia)try{
            if("video".equals(e[1]))((VideoView)e[0]).start();
            else if("anim".equals(e[1]))((Animatable)e[0]).start();
            else e[0].getClass().getMethod("play").invoke(e[0]);
        } catch(Throwable ignored){
        }
        pausedMedia.clear();
    }
    // eightbitlab BlurView (1635): fields a=controller,b=overlayColor,c=final
    // boolean. Verified in host dex: controller field type is an INTERFACE
    // (db2) whose sole boolean method b(Z) returns that interface; impls
    // (koh/yfg) declare b(Z)Ldb2;. An earlier build searched the impl class for a
    // setter returning the impl class, found none (log blurOff=0), so blur
    // was never switched off. Match on the field type instead and invoke
    // the interface method. Fail-open.
    private boolean callBlurController(View v,boolean enabled){
        if(!v.getClass().getName().equals("eightbitlab.com.blurview.BlurView")) return false;
        try{
            for(Field f:v.getClass().getDeclaredFields()){
                if(f.getType().isPrimitive()||f.getType()==String.class) continue;
                f.setAccessible(true);
                Object ctl=f.get(v);
                if(ctl==null) continue;
                Method found=null;
                int n=0;
                for(Method m:f.getType().getMethods()) if(m.getParameterCount()==1&&m.getParameterTypes()[0]==boolean.class &&m.getReturnType()==f.getType()){
                    found=m;
                    n++;
                }
                if(n==1){
                    found.invoke(ctl,enabled);
                    return true;
                }
            }
        } catch(Throwable ignored){
        }
        return false;
    }
    private void callBlur(View v,boolean enabled){
        String cls=v.getClass().getName().toLowerCase(Locale.US);
        if(!cls.contains("blur")) return;
        for(String m:new String[]{
            "setBlurEnabled","setBlurAutoUpdate","setAutoUpdate"
        }
        ) try{
            Method mm=v.getClass().getMethod(m,boolean.class);
            mm.invoke(v,enabled);
            return;
        } catch(Throwable ignored){
        }
    }
    private void walk(View v,int depth,List<View> out){
        if(v==null||depth>14||out.size()>=12||v.getVisibility()!=View.VISIBLE)return;
        String id="";
        try{
            id=v.getId()==View.NO_ID?"":v.getResources().getResourceEntryName(v.getId());
        } catch(Throwable ignored){
        }
        String cls=v.getClass().getName().toLowerCase(Locale.US);
        if((cls.contains("blur")||id.contains("blur")||id.equals("top_and_bottom_gradients")) && v.getWidth()>200 && v.getHeight()>40) out.add(v);
        if(v instanceof ViewGroup){
            ViewGroup g=(ViewGroup)v;
            for(int i=0;i<g.getChildCount();i++)walk(g.getChildAt(i),depth+1,out);
        }
    }
    private final class TouchHandler implements InvocationHandler{
        private final Window.Callback delegate;
        private final View root;
        TouchHandler(Window.Callback d,View r){
            delegate=d;
            root=r;
        }
        public Object invoke(Object proxy,Method m,Object[] args)throws Throwable{
            if(!closed&&"dispatchTouchEvent".equals(m.getName())&&args!=null&&args.length==1&&args[0] instanceof MotionEvent){
                MotionEvent e=(MotionEvent)args[0];
                int act=e.getActionMasked();
                if(act==MotionEvent.ACTION_DOWN) downY=e.getY();
                else if(act==MotionEvent.ACTION_MOVE&&Math.abs(e.getY()-downY)>10){
                    lastScrollMs=SystemClock.uptimeMillis();
                    freeze(root);
                    main.removeCallbacks(restore);
                    main.postDelayed(restore,400);
                } else if(act==MotionEvent.ACTION_UP||act==MotionEvent.ACTION_CANCEL){
                    lastScrollMs=SystemClock.uptimeMillis();
                    main.removeCallbacks(restore);
                    main.postDelayed(restore,500);
                }
            }
            if(delegate==null) return m.getReturnType()==boolean.class?false:null;
            try{
                return m.invoke(delegate,args);
            } catch(InvocationTargetException ex){
                throw ex.getCause();
            }
        }
    }
}
