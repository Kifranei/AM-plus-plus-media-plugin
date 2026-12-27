package dev.kifranei.ampp.media;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
/**
 * 1.4.2.13: AM++ main module's Fantastic lyric view logs a red ERROR
 * ("Fantastic lyric view clock failed / Native lyric chrome scroll listener
 * is missing") whenever it cannot mount because the native lyrics list has
 * no chrome scroll listener. That failure is already caught inside AM++
 * (tick runCatching -> failDocument, falls back to native/Tcrrry lyrics),
 * is non-fatal and does not crash; the red LSPosed entry only misleads
 * crash triage (it sat next to real AMLand prewarm crashes). This guard
 * intercepts exactly that one log call in ModernXposedRuntime.log and
 * downgrades it to a throttled INFO line in the media plugin diagnostics.
 * Every other message/error passes through untouched.
 */
final class FantasticLyricLogGuard implements AutoCloseable {
 private final PluginScope scope = new PluginScope();
 private final AtomicInteger suppressed = new AtomicInteger();
 private final AtomicLong lastLogMs = new AtomicLong();
 private boolean installed;
 static FantasticLyricLogGuard install() {
  FantasticLyricLogGuard g = new FantasticLyricLogGuard();
  g.installed = g.hook();
  if (g.installed) g.scope.activate();
  FileLogger.INSTANCE.log("FANTASTICGUARD", "fix installed 1.4.2.14 hooked=" + g.installed);
  return g;
 }
 private boolean hook() {
  String name = "dev.amenhancer.module.hook.ModernXposedRuntime";
  ClassLoader[] loaders = {
   FantasticLyricLogGuard.class.getClassLoader(),
   Thread.currentThread().getContextClassLoader(),
   MediaRuntime.INSTANCE.getContext().getClass().getClassLoader(),
  };
  for (ClassLoader loader : loaders) {
   try {
    Class<?> cls = loader == null ? Class.forName(name) : Class.forName(name, false, loader);
    Method log = cls.getDeclaredMethod("log", String.class, Throwable.class);
    log.setAccessible(true);
    boolean ok = MediaRuntime.INSTANCE.hookMethod(log, new PluginMethodHook() {
     @Override public void beforeHookedMethod(MethodHookParam param) {
      Object[] args = param.getArgs();
      if (args == null || args.length < 2) return;
      if (!"Fantastic lyric view clock failed".equals(args[0])) return;
      Object err = args[1];
      if (!(err instanceof Throwable)) return;
      String msg = ((Throwable) err).getMessage();
      if (msg == null || !msg.contains("Native lyric chrome scroll listener is missing")) return;
      int n = suppressed.incrementAndGet();
      long now = System.currentTimeMillis();
      long last = lastLogMs.get();
      if (n == 1 || now - last >= 60000L) {
       lastLogMs.set(now);
       FileLogger.INSTANCE.log("FANTASTICGUARD",
        "suppressed non-fatal Fantastic lyric mount error (missing chrome scroll listener, fallback lyrics) count=" + n);
      }
      param.setResult(null);
     }
    }, scope);
    if (ok) return true;
   } catch (Throwable ignored) {}
  }
  return false;
 }
 TargetCapabilityInstall status() {
  return installed
   ? new TargetCapabilityInstall.Active("已启用（Fantastic 歌词无监听红色报错降级为诊断信息）")
   : new TargetCapabilityInstall.Unsupported("未找到 AM++ 日志入口，红色报错未抑制");
 }
 public void close() { scope.close(); }
}
