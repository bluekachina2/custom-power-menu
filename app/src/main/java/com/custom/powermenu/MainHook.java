package com.custom.powermenu;

import android.app.Dialog;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.res.Resources;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.media.MediaScannerConnection;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Locale;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Replaces the Motorola SystemUI "lite" power menu (pill with a 2-column grid)
 * with a plain vertical stack: Power off (red), Restart (green), Recovery (blue).
 *
 * 1) GlobalActionsDialogLite.createActionItems() -> keep only ShutDownAction and
 *    RestartAction, drop Emergency & co, append a Recovery action (runtime proxy).
 * 2) ActionsDialogLite.initializeLayout() -> hide the stock pill and add our own
 *    centered vertical column. Clicks are routed through the stock adapter, so
 *    dismiss logic, long-press (safe mode) and policy checks stay stock.
 */
public class MainHook implements IXposedHookLoadPackage {

    private static final String LOG = "[CustomPowerMenu] ";
    private static final String SYSTEMUI = "com.android.systemui";
    private static final String MODULE_PKG = "com.custom.powermenu";
    private static final String GA = "com.android.systemui.globalactions.GlobalActionsDialogLite";
    private static final String VIEW_TAG = "custom_power_menu_column";

    /** Hide the Recovery entry while a secure lock screen is showing. */
    private static final boolean HIDE_RECOVERY_WHEN_LOCKED = true;

    private static Resources sModRes;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lp) {
        if (!SYSTEMUI.equals(lp.packageName)) return;
        final ClassLoader cl = lp.classLoader;

        try {
            XposedHelpers.findAndHookMethod(GA, cl, "createActionItems", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        rebuildItems(param.thisObject, cl);
                    } catch (Throwable t) {
                        XposedBridge.log(LOG + "rebuildItems failed: " + t);
                        XposedBridge.log(t);
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(LOG + "hook createActionItems failed: " + t);
        }

        try {
            XposedHelpers.findAndHookMethod(GA + "$ActionsDialogLite", cl, "initializeLayout", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        buildColumn((Dialog) param.thisObject, cl);
                    } catch (Throwable t) {
                        XposedBridge.log(LOG + "buildColumn failed: " + t);
                        XposedBridge.log(t);
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(LOG + "hook initializeLayout failed: " + t);
        }
    }

    // ------------------------------------------------------------------ items

    @SuppressWarnings("unchecked")
    private static void rebuildItems(Object ga, ClassLoader cl) {
        Class<?> shutCls = XposedHelpers.findClass(GA + "$ShutDownAction", cl);
        Class<?> restartCls = XposedHelpers.findClass(GA + "$RestartAction", cl);
        Class<?> actionCls = XposedHelpers.findClass(GA + "$Action", cl);

        ArrayList<Object> items = (ArrayList<Object>) XposedHelpers.getObjectField(ga, "mItems");
        ArrayList<Object> overflow = (ArrayList<Object>) XposedHelpers.getObjectField(ga, "mOverflowItems");
        ArrayList<Object> power = (ArrayList<Object>) XposedHelpers.getObjectField(ga, "mPowerItems");
        Context ctx = (Context) XposedHelpers.getObjectField(ga, "mContext");

        Object shut = findInstance(shutCls, items, overflow, power);
        Object restart = findInstance(restartCls, items, overflow, power);
        if (shut == null) shut = XposedHelpers.newInstance(shutCls, ga);
        if (restart == null) restart = XposedHelpers.newInstance(restartCls, ga);

        items.clear();
        items.add(shut);
        items.add(restart);
        if (!(HIDE_RECOVERY_WHEN_LOCKED && isSecurelyLocked(ctx))) {
            items.add(newRecoveryAction(actionCls, ctx));
        }
        try {
            Class<?> shotCls = XposedHelpers.findClass(GA + "$ScreenshotAction", cl);
            items.add(XposedHelpers.newInstance(shotCls, ga));
        } catch (Throwable t) {
            XposedBridge.log(LOG + "screenshot action unavailable: " + t);
        }
        overflow.clear();
    }

    @SafeVarargs
    private static Object findInstance(Class<?> cls, ArrayList<Object>... lists) {
        for (ArrayList<Object> l : lists) {
            for (Object o : l) if (cls.isInstance(o)) return o;
        }
        return null;
    }

    private static boolean isSecurelyLocked(Context ctx) {
        KeyguardManager km = ctx.getSystemService(KeyguardManager.class);
        return km != null && km.isKeyguardLocked() && km.isKeyguardSecure();
    }

    /** Recovery entry as a dynamic implementation of the SystemUI Action interface. */
    private static Object newRecoveryAction(Class<?> actionCls, final Context sysCtx) {
        return Proxy.newProxyInstance(actionCls.getClassLoader(), new Class<?>[]{actionCls},
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method m, Object[] args) {
                        String n = m.getName();
                        if (m.getDeclaringClass() == Object.class) {
                            if (n.equals("equals")) return proxy == args[0];
                            if (n.equals("hashCode")) return System.identityHashCode(proxy);
                            return "RecoveryAction";
                        }
                        try {
                            switch (n) {
                                case "onPress":
                                    rebootToRecovery(sysCtx);
                                    return null;
                                case "create": {
                                    Context c = (Context) args[0];
                                    return makeItem(c, recoveryIcon(c), recoveryLabel(c), null, null);
                                }
                                case "getIcon":
                                    return recoveryIcon((Context) args[0]);
                                case "getMessage":
                                    return recoveryLabel(sysCtx);
                                case "getMessageResId":
                                    return 0;
                                case "showBeforeProvisioning":
                                    return false;
                            }
                        } catch (Throwable t) {
                            XposedBridge.log(LOG + "proxy " + n + " failed: " + t);
                            if (n.equals("create")) return new View((Context) args[0]);
                        }
                        Class<?> rt = m.getReturnType();
                        if (rt == boolean.class) return true;
                        if (rt == int.class) return 0;
                        if (rt == long.class) return 0L;
                        if (rt == float.class) return 0f;
                        return null;
                    }
                });
    }

    /** Full-screen capture with the power menu still open (needs root grant for System UI). */
    private static void captureScreen(final Context ctx) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                String dir = "/sdcard/Pictures/Screenshots";
                String path = dir + "/PowerMenu_"
                        + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".png";
                boolean ok = false;
                try {
                    Process p = new ProcessBuilder("su", "-c", "mkdir -p " + dir + " && screencap -p " + path)
                            .redirectErrorStream(true).start();
                    ok = p.waitFor() == 0;
                } catch (Throwable t) {
                    XposedBridge.log(LOG + "screencap failed: " + t);
                }
                if (ok) {
                    MediaScannerConnection.scanFile(ctx, new String[]{path}, new String[]{"image/png"}, null);
                }
                final boolean saved = ok;
                new Handler(Looper.getMainLooper()).post(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            Resources r = modRes(ctx);
                            Toast.makeText(ctx, r.getString(saved ? R.string.screenshot_saved
                                    : R.string.screenshot_failed), Toast.LENGTH_SHORT).show();
                        } catch (Throwable ignored) { }
                    }
                });
            }
        }, "custom-power-menu-screenshot").start();
    }

    private static void rebootToRecovery(final Context ctx) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    ctx.getSystemService(PowerManager.class).reboot("recovery");
                    return;
                } catch (Throwable t) {
                    XposedBridge.log(LOG + "PowerManager.reboot(recovery) failed: " + t);
                }
                try {
                    Process p = new ProcessBuilder("su", "-c", "reboot recovery")
                            .redirectErrorStream(true).start();
                    if (p.waitFor() == 0) return;
                } catch (Throwable t) {
                    XposedBridge.log(LOG + "su reboot recovery failed: " + t);
                }
                new Handler(Looper.getMainLooper()).post(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            Toast.makeText(ctx, modRes(ctx).getString(R.string.recovery_failed),
                                    Toast.LENGTH_LONG).show();
                        } catch (Throwable ignored) { }
                    }
                });
            }
        }, "custom-power-menu-recovery").start();
    }

    // ----------------------------------------------------------------- layout

    private static void buildColumn(Dialog dialog, ClassLoader cl) throws Throwable {
        View list = dialog.findViewById(android.R.id.list);          // stock pill
        if (list == null || !(list.getParent() instanceof ViewGroup)) return;
        ViewGroup stockLayout = (ViewGroup) list.getParent();         // GlobalActionsLayoutLite
        if (!(stockLayout.getParent() instanceof ViewGroup)) return;
        ViewGroup root = (ViewGroup) stockLayout.getParent();         // constraint container

        View old = root.findViewWithTag(VIEW_TAG);
        if (old != null) root.removeView(old);

        Context ctx = dialog.getContext();
        Object adapter = XposedHelpers.getObjectField(dialog, "mAdapter");
        Class<?> shutCls = XposedHelpers.findClass(GA + "$ShutDownAction", cl);
        Class<?> restartCls = XposedHelpers.findClass(GA + "$RestartAction", cl);
        Class<?> shotCls = XposedHelpers.findClass(GA + "$ScreenshotAction", cl);
        int count = (Integer) XposedHelpers.callMethod(adapter, "getCount");

        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setTag(VIEW_TAG);

        Resources mr = modRes(ctx);
        for (int i = 0; i < count; i++) {
            Object action = XposedHelpers.callMethod(adapter, "getItem", i);
            if (action == null) continue;
            Drawable icon;
            CharSequence label;
            if (shutCls.isInstance(action)) {
                icon = mr.getDrawable(R.drawable.ic_power_off, null);
                label = stockLabel(ctx, action);
            } else if (restartCls.isInstance(action)) {
                icon = mr.getDrawable(R.drawable.ic_restart, null);
                label = stockLabel(ctx, action);
            } else if (shotCls.isInstance(action)) {
                icon = mr.getDrawable(R.drawable.ic_screenshot, null);
                label = stockLabel(ctx, action);
            } else if (Proxy.isProxyClass(action.getClass())) {
                icon = recoveryIcon(ctx);
                label = recoveryLabel(ctx);
            } else {
                continue; // anything else is intentionally not shown
            }
            final int idx = col.getChildCount();
            final Object ad = adapter;
            final boolean isShot = shotCls.isInstance(action);
            // index into the adapter == position among the items we iterate
            final int adapterIndex = i;
            View item = makeItem(ctx, icon, label,
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            if (isShot) {
                                // Not via the adapter: it would dismiss the menu before capturing.
                                captureScreen(v.getContext());
                                return;
                            }
                            try {
                                XposedHelpers.callMethod(ad, "onClickItem", adapterIndex);
                            } catch (Throwable t) {
                                XposedBridge.log(LOG + "click failed: " + t);
                            }
                        }
                    },
                    new View.OnLongClickListener() {
                        @Override
                        public boolean onLongClick(View v) {
                            try {
                                return (Boolean) XposedHelpers.callMethod(ad, "onLongClickItem", adapterIndex);
                            } catch (Throwable t) {
                                return false;
                            }
                        }
                    });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = idx == 0 ? 0 : dp(ctx, 40);
            col.addView(item, lp);
        }
        if (col.getChildCount() == 0) return;

        ViewGroup.LayoutParams lp = cloneParams(root, stockLayout.getLayoutParams());
        root.addView(col, lp);
        stockLayout.setVisibility(View.INVISIBLE);
    }

    /**
     * Copy the stock layout's params (centered via four parent constraints) onto fresh params
     * of the same class by copying primitive/String fields only. Works regardless of
     * obfuscated field names and avoids sharing ConstraintWidget instances.
     */
    private static ViewGroup.LayoutParams cloneParams(ViewGroup root, ViewGroup.LayoutParams orig) throws Throwable {
        ViewGroup.LayoutParams copy = (ViewGroup.LayoutParams)
                XposedHelpers.callMethod(root, "generateDefaultLayoutParams");
        if (copy.getClass() != orig.getClass()) return copy;
        for (Class<?> k = orig.getClass(); k != null && k != Object.class; k = k.getSuperclass()) {
            for (Field f : k.getDeclaredFields()) {
                int mod = f.getModifiers();
                if (Modifier.isStatic(mod) || Modifier.isFinal(mod)) continue;
                Class<?> t = f.getType();
                if (!(t.isPrimitive() || t == String.class)) continue;
                f.setAccessible(true);
                f.set(copy, f.get(orig));
            }
        }
        copy.width = ViewGroup.LayoutParams.WRAP_CONTENT;
        copy.height = ViewGroup.LayoutParams.WRAP_CONTENT;
        return copy;
    }

    private static CharSequence stockLabel(Context ctx, Object action) {
        CharSequence msg = (CharSequence) XposedHelpers.callMethod(action, "getMessage");
        if (msg == null) {
            int id = (Integer) XposedHelpers.callMethod(action, "getMessageResId");
            if (id != 0) msg = ctx.getText(id);
        }
        return msg == null ? "" : msg;
    }

    /** Icon + label, ids match the stock grid item so stock code stays happy. */
    private static View makeItem(Context ctx, Drawable icon, CharSequence label,
                                 View.OnClickListener click, View.OnLongClickListener longClick) {
        LinearLayout item = new LinearLayout(ctx);
        item.setOrientation(LinearLayout.VERTICAL);
        item.setGravity(Gravity.CENTER_HORIZONTAL);
        item.setPadding(dp(ctx, 28), dp(ctx, 10), dp(ctx, 28), dp(ctx, 10));
        item.setContentDescription(label);

        TypedValue tv = new TypedValue();
        if (ctx.getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)
                && tv.resourceId != 0) {
            item.setBackgroundResource(tv.resourceId);
        }

        ImageView iv = new ImageView(ctx);
        iv.setId(android.R.id.icon);
        iv.setImageDrawable(icon);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        item.addView(iv, new LinearLayout.LayoutParams(dp(ctx, 56), dp(ctx, 56)));

        TextView text = new TextView(ctx);
        text.setId(android.R.id.message);
        text.setText(label);
        text.setTextColor(0xFFFFFFFF);
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        text.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        text.setGravity(Gravity.CENTER);
        text.setSingleLine(true);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(ctx, 8);
        item.addView(text, tlp);

        if (click != null) {
            item.setOnClickListener(click);
            if (longClick != null) item.setOnLongClickListener(longClick);
        }
        return item;
    }

    // -------------------------------------------------------------- resources

    private static synchronized Resources modRes(Context ctx) throws Exception {
        if (sModRes == null) {
            sModRes = ctx.createPackageContext(MODULE_PKG, Context.CONTEXT_IGNORE_SECURITY).getResources();
        }
        return sModRes;
    }

    private static Drawable recoveryIcon(Context ctx) throws Exception {
        return modRes(ctx).getDrawable(R.drawable.ic_recovery, null);
    }

    private static CharSequence recoveryLabel(Context ctx) {
        try {
            return modRes(ctx).getString(R.string.recovery_mode);
        } catch (Throwable t) {
            return "Recovery mode";
        }
    }

    private static int dp(Context ctx, int v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }
}
