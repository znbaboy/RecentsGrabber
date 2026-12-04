package io.github.znbaboy.recentsgrabber;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.RectF;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Pixel Launcher's way of reading a recents card: ask Android System Intelligence through the
 * system's ContentSuggestionsManager. The system server captures the task snapshot itself, so the
 * launcher never encodes or sends a picture. Results are cached per task for one recents visit.
 */
final class Asi {

    static final String KEY_TEXTS = "texts";
    static final String KEY_BOXES = "boxes";
    static final String KEY_LINES = "lines";
    static final String KEY_ROWS = "rows";
    static final String KEY_LINE_BOXES = "lineBoxes";
    static final String KEY_OBJECTS = "objects";
    static final String KEY_CODES = "codes";
    static final String KEY_CODE_VALUES = "codeValues";
    /** Smart selections: word index pairs (start, end), inclusive. */
    static final String KEY_SMART = "smart";

    private static final int LONG_PRESS = 1;
    private static final int SELECT_MODE = 6;
    private static final int TYPE_TEXT = 1;
    private static final int TYPE_IMAGE = 2;
    private static final int TYPE_BARCODE = 3;
    private static final long TIMEOUT_MS = 5000;

    static final class Entry {
        /** Size of the card picture when asked; boxes come back in these pixels. */
        final int width, height;
        /** Whole card (Select button) rather than the area around a long-press. */
        final boolean full;
        Bundle result;
        boolean done;
        final List<Consumer<Entry>> waiters = new ArrayList<>();

        Entry(int width, int height, boolean full) {
            this.width = width;
            this.height = height;
            this.full = full;
        }
    }

    private static final Map<Integer, Entry> sEntries = new HashMap<>();
    private static final Handler sMain = new Handler(Looper.getMainLooper());
    private static ExecutorService sExec;

    private Asi() { }

    private static synchronized ExecutorService exec() {
        if (sExec == null) sExec = Executors.newSingleThreadExecutor(r -> new Thread(r, "RecentsGrabber-asi"));
        return sExec;
    }

    /** Hot reload: the old generation leaves no thread behind. */
    static synchronized void shutdown() {
        if (sExec != null) sExec.shutdownNow();
        sExec = null;
        sEntries.clear();
    }

    /** A new recents visit: earlier readings may be out of date. Main thread. */
    static void newVisit() {
        sEntries.clear();
    }

    @android.annotation.SuppressLint("WrongConstant")  // Hidden system service name.
    private static Object manager(Context ctx) {
        try {
            Object m = ctx.getSystemService("content_suggestions");
            if (m == null) return null;
            return (Boolean) m.getClass().getMethod("isEnabled").invoke(m) ? m : null;
        } catch (Throwable t) {
            Hook.log("content suggestions: " + t);
            return null;
        }
    }

    /** Whether Android System Intelligence can read cards on this device. */
    static boolean available(Context ctx) {
        return manager(ctx) != null;
    }

    /** The finished reading for this task, if it covers what's needed. Main thread. */
    static Entry ready(int taskId, boolean needFull) {
        Entry e = sEntries.get(taskId);
        return e != null && e.done && (e.full || !needFull) ? e : null;
    }

    /**
     * Asks for the task's content unless this visit already has (or is getting) enough of it.
     * Main thread.
     *
     * @param taskContainer the card's TaskContainer
     * @param focus area around a long-press in card-picture pixels, or null for the whole card
     */
    static void request(Context ctx, Object taskContainer, int picW, int picH, RectF focus,
            Consumer<Entry> callback) {
        Object task = Ref.call(taskContainer, "getTask");
        int taskId = Ref.getInt(Ref.get(task, "key"), "id");
        boolean full = focus == null;
        Entry e = sEntries.get(taskId);
        if (e == null || (full && !e.full)) {
            Entry old = e;
            e = new Entry(picW, picH, full);
            if (old != null && !old.done) e.waiters.addAll(old.waiters);
            sEntries.put(taskId, e);
            ask(ctx, taskContainer, task, taskId, focus, e);
        }
        if (callback == null) return;
        if (e.done) callback.accept(e);
        else e.waiters.add(callback);
    }

    private static void ask(Context ctx, Object container, Object task, int taskId, RectF focus,
            Entry e) {
        Context app = ctx.getApplicationContext();
        ComponentName cn = component(task);
        String pkg = cn != null ? cn.getPackageName() : "";
        String cls = cn != null ? cn.getClassName() : "";
        boolean primary = isRunning(container, taskId);
        float density = ctx.getResources().getDisplayMetrics().density;
        boolean rtl = TextUtils.getLayoutDirectionFromLocale(Locale.getDefault())
                == android.view.View.LAYOUT_DIRECTION_RTL;
        long captured = System.currentTimeMillis();

        Bundle interaction = new Bundle();
        interaction.putLong("screenSessionId", 0L);
        interaction.putBundle("focusRect", focus == null ? null : rect(focus));
        interaction.putBoolean("expandFocusRect", true);
        interaction.putInt("focusRectExpandPx", Math.round(400 * density));
        interaction.putBundle("previousContents", null);
        interaction.putBoolean("requestStats", false);
        interaction.putBoolean("requestDebugInfo", false);
        interaction.putBoolean("isRtlContent", rtl);
        interaction.putBoolean("disallowCopyPaste", false);
        interaction.putInt("versionCode", 1);
        interaction.putParcelableArrayList("interactionEvents", null);
        Bundle type = new Bundle();
        type.putInt("value", focus == null ? SELECT_MODE : LONG_PRESS);
        interaction.putBundle("interactionType", type);
        interaction.putBoolean("isPrimaryTask", primary);

        Bundle extras = new Bundle();
        extras.putString("PackageName", pkg);
        extras.putString("ActivityName", cls);
        extras.putInt("TaskId", taskId);
        extras.putLong("CaptureTimestampMs", captured);
        extras.putBundle("InteractionContext", interaction);
        extras.putBundle("AssistBundle", null);
        extras.putBundle("ParsedViewHierarchy", null);
        extras.putInt("Version", 4);
        extras.putInt("BundleTypedVersion", 3);

        Bundle image = new Bundle();
        image.putInt("CONTEXT_IMAGE_BUNDLE_VERSION_KEY", 1);
        image.putBoolean("CONTEXT_IMAGE_PRIMARY_TASK_KEY", primary);
        image.putString("CONTEXT_IMAGE_PACKAGE_NAME_KEY", pkg);
        image.putString("CONTEXT_IMAGE_ACTIVITY_NAME_KEY", cls);
        image.putLong("CONTEXT_IMAGE_CAPTURE_TIME_MS_KEY", captured);

        boolean[] finished = {false};
        Runnable timeout = () -> finish(e, null, finished);
        sMain.postDelayed(timeout, TIMEOUT_MS);
        exec().execute(() -> {
            try {
                Object mgr = manager(app);
                if (mgr == null) {
                    sMain.post(() -> finish(e, null, finished));
                    return;
                }
                Class<?> mc = mgr.getClass();
                image.putLong("CAPTURE_TIME_MS", System.currentTimeMillis());
                mc.getMethod("provideContextImage", int.class, Bundle.class).invoke(mgr, taskId, image);

                ClassLoader cl = mc.getClassLoader();
                Class<?> builder = Class.forName("android.app.contentsuggestions.SelectionsRequest$Builder", false, cl);
                Object b = builder.getConstructor(int.class).newInstance(taskId);
                builder.getMethod("setExtras", Bundle.class).invoke(b, extras);
                Object request = builder.getMethod("build").invoke(b);

                Class<?> cbClass = Class.forName(
                        "android.app.contentsuggestions.ContentSuggestionsManager$SelectionsCallback", false, cl);
                Object cb = Proxy.newProxyInstance(cl, new Class<?>[]{cbClass}, (proxy, m, args) -> {
                    if ("onContentSelectionsAvailable".equals(m.getName())) {
                        Bundle out = null;
                        try {
                            List<?> list = (List<?>) args[1];
                            if (list != null && !list.isEmpty()) {
                                Bundle sel = (Bundle) list.get(0).getClass().getMethod("getExtras").invoke(list.get(0));
                                out = parse(sel);
                            }
                        } catch (Throwable t) {
                            Hook.log("ASI result: " + t);
                        }
                        Bundle r = out;
                        sMain.post(() -> {
                            sMain.removeCallbacks(timeout);
                            finish(e, r, finished);
                        });
                        return null;
                    }
                    if ("hashCode".equals(m.getName())) return System.identityHashCode(proxy);
                    if ("equals".equals(m.getName())) return proxy == args[0];
                    if ("toString".equals(m.getName())) return "RecentsGrabber.SelectionsCallback";
                    return null;
                });
                Method suggest = mc.getMethod("suggestContentSelections", request.getClass(),
                        java.util.concurrent.Executor.class, cbClass);
                suggest.invoke(mgr, request, (java.util.concurrent.Executor) Runnable::run, cb);
            } catch (Throwable t) {
                Hook.log("ASI request: " + (t.getCause() != null ? t.getCause() : t));
                sMain.post(() -> finish(e, null, finished));
            }
        });
    }

    private static void finish(Entry e, Bundle result, boolean[] finished) {
        if (finished[0]) return;
        finished[0] = true;
        e.result = result;
        e.done = true;
        for (Consumer<Entry> w : e.waiters) w.accept(e);
        e.waiters.clear();
    }

    private static Bundle rect(RectF r) {
        Bundle b = new Bundle();
        b.putFloat("left", r.left);
        b.putFloat("top", r.top);
        b.putFloat("width", r.width());
        b.putFloat("height", r.height());
        return b;
    }

    private static ComponentName component(Object task) {
        try {
            Object top = Ref.get(task, "topActivity");
            if (top instanceof ComponentName) return (ComponentName) top;
        } catch (Throwable ignored) { }
        try {
            Intent base = (Intent) Ref.get(Ref.get(task, "key"), "baseIntent");
            return base != null ? base.getComponent() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isRunning(Object container, int taskId) {
        try {
            Object taskView = Ref.call(container, "getTaskView");
            Object rv = Ref.call(taskView, "getRecentsView");
            Object running = Ref.call(rv, "getRunningTaskView");
            return running != null && running == taskView;
        } catch (Throwable t) {
            return false;
        }
    }

    // ---- Result: ASI's contents into the overlay's word/box arrays --------------------------

    /** ASI's "Contents" bundle into word texts, boxes, lines, paragraphs, pictures and codes. */
    static Bundle parse(Bundle extras) {
        if (extras == null) return null;
        Bundle contents = extras.getBundle("Contents");
        if (contents == null) {
            Hook.log("ASI reply without contents: " + extras.keySet());
            return null;
        }
        ArrayList<Bundle> groups = bundles(contents, "contentGroups");
        if (groups == null) return new Bundle();

        List<String> texts = new ArrayList<>();
        List<float[]> boxes = new ArrayList<>();
        List<Integer> lines = new ArrayList<>();
        List<Integer> rows = new ArrayList<>();
        List<float[]> objects = new ArrayList<>();
        List<float[]> codes = new ArrayList<>();
        List<String> codeValues = new ArrayList<>();
        List<Integer> smart = new ArrayList<>();
        Map<Long, Integer> lineIndex = new HashMap<>();
        List<RectF> lineBoxes = new ArrayList<>();
        int rectCount = 0, dropped = 0, duplicates = 0;
        // ASI can describe the same screen in more than one group (Pixel shows one group at a
        // time); the same word in the same place is kept once.
        Map<String, Integer> seen = new HashMap<>();

        for (int g = 0; g < groups.size(); g++) {
            Bundle group = groups.get(g);
            if (group == null) continue;
            String groupText = group.getString("text");
            ArrayList<Bundle> rects = bundles(group, "contentRects");
            if (rects == null) continue;
            int[] wordOf = new int[rects.size()];
            for (int i = 0; i < rects.size(); i++) {
                wordOf[i] = -1;
                Bundle cr = rects.get(i);
                if (cr == null) continue;
                rectCount++;
                Bundle rb = cr.getBundle("rect");
                if (rb == null) continue;
                float l = rb.getFloat("left"), t = rb.getFloat("top");
                float[] box = {l, t, l + rb.getFloat("width"), t + rb.getFloat("height")};
                Bundle ct = cr.getBundle("contentType");
                int type = ct != null ? ct.getInt("value") : TYPE_TEXT;
                String text = cr.getString("text");
                if (TextUtils.isEmpty(text) && groupText != null && cr.containsKey("endChar")) {
                    int s = cr.getInt("beginChar"), en = cr.getInt("endChar");
                    if (s >= 0 && en <= groupText.length() && s < en) text = groupText.substring(s, en);
                }
                if (type == TYPE_IMAGE) {
                    objects.add(box);
                } else if (type == TYPE_BARCODE) {
                    String v = !TextUtils.isEmpty(text) ? text : cr.getString("contentUri");
                    codes.add(box);
                    codeValues.add(v != null ? v : "");
                } else if (TextUtils.isEmpty(text)) {
                    dropped++;
                } else if (seen.containsKey(key(text, box))) {
                    // Smart selections in this group still point at the word kept earlier.
                    wordOf[i] = seen.get(key(text, box));
                    duplicates++;
                } else {
                    seen.put(key(text, box), texts.size());
                    long key = ((long) g << 32) | (cr.getInt("lineId") & 0xffffffffL);
                    Integer line = lineIndex.get(key);
                    if (line == null) {
                        line = lineBoxes.size();
                        lineIndex.put(key, line);
                        lineBoxes.add(new RectF(box[0], box[1], box[2], box[3]));
                    } else {
                        lineBoxes.get(line).union(box[0], box[1], box[2], box[3]);
                    }
                    wordOf[i] = texts.size();
                    texts.add(text.trim());
                    boxes.add(box);
                    lines.add(line);
                    rows.add(g);
                }
            }
            ArrayList<Bundle> selections = bundles(group, "selections");
            if (selections == null) continue;
            for (Bundle s : selections) {
                if (s == null) continue;
                ArrayList<Integer> idx = s.getIntegerArrayList("rectIndices");
                if (idx == null || idx.isEmpty()) continue;
                int lo = Integer.MAX_VALUE, hi = -1;
                for (Integer ri : idx) {
                    if (ri == null || ri < 0 || ri >= wordOf.length || wordOf[ri] < 0) continue;
                    lo = Math.min(lo, wordOf[ri]);
                    hi = Math.max(hi, wordOf[ri]);
                }
                if (hi >= 0 && hi > lo) {
                    smart.add(lo);
                    smart.add(hi);
                }
            }
        }

        // Counts only (never the screen's text) in the LSPosed log, for troubleshooting.
        Hook.log("ASI reply: " + groups.size() + " groups, " + rectCount + " boxes, "
                + texts.size() + " words, " + duplicates + " duplicates, " + dropped + " empty, "
                + objects.size() + " images, " + codes.size() + " codes");

        Bundle out = new Bundle();
        out.putStringArray(KEY_TEXTS, texts.toArray(new String[0]));
        out.putFloatArray(KEY_BOXES, flat(boxes));
        int[] ln = new int[lines.size()], rw = new int[rows.size()];
        for (int i = 0; i < ln.length; i++) {
            ln[i] = lines.get(i);
            rw[i] = rows.get(i);
        }
        out.putIntArray(KEY_LINES, ln);
        out.putIntArray(KEY_ROWS, rw);
        List<float[]> lb = new ArrayList<>();
        for (RectF r : lineBoxes) lb.add(new float[]{r.left, r.top, r.right, r.bottom});
        out.putFloatArray(KEY_LINE_BOXES, flat(lb));
        out.putFloatArray(KEY_OBJECTS, flat(objects));
        out.putFloatArray(KEY_CODES, flat(codes));
        out.putStringArray(KEY_CODE_VALUES, codeValues.toArray(new String[0]));
        int[] sm = new int[smart.size()];
        for (int i = 0; i < sm.length; i++) sm[i] = smart.get(i);
        out.putIntArray(KEY_SMART, sm);
        return out;
    }

    /** A word and where it is, to spot the same word repeated in another group. */
    private static String key(String text, float[] box) {
        return text + '@' + Math.round(box[0]) + ',' + Math.round(box[1]) + ','
                + Math.round(box[2]) + ',' + Math.round(box[3]);
    }

    @SuppressWarnings("deprecation")
    private static ArrayList<Bundle> bundles(Bundle b, String key) {
        ArrayList<android.os.Parcelable> list = b.getParcelableArrayList(key);
        if (list == null) return null;
        ArrayList<Bundle> out = new ArrayList<>(list.size());
        for (android.os.Parcelable p : list) out.add(p instanceof Bundle ? (Bundle) p : null);
        return out;
    }

    private static float[] flat(List<float[]> list) {
        float[] out = new float[list.size() * 4];
        for (int i = 0; i < list.size(); i++) System.arraycopy(list.get(i), 0, out, i * 4, 4);
        return out;
    }
}
