package com.auto.master.agent;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.*;
import android.util.Base64;
import android.util.DisplayMetrics;
import android.view.ContextThemeWrapper;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import com.auto.master.auto.AutoAccessibilityService;
import com.auto.master.auto.ScriptExecuteContext;
import com.auto.master.capture.ScreenCapture;
import com.auto.master.capture.ScreenCaptureManager;
import com.auto.master.utils.OpenCVHelper;
import com.google.gson.*;
import org.opencv.core.Mat;
import java.io.ByteArrayOutputStream;
import java.util.*;
import java.util.concurrent.*;

/** Android effects stay behind this boundary; all actions are revalidated on the main thread. */
public final class AndroidAgentEnvironment implements AgentEngine.Environment, AutoCloseable {
    private final AutoAccessibilityService service;
    private final Set<String> allowed;
    private final boolean vision;
    private final ScriptExecuteContext session;
    private final AgentEngine.Control control;
    private final boolean fullAccess;
    private final java.util.function.Consumer<String> captureEvents;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean closed;
    private volatile AlertDialog approval;
    private Snapshot observed;
    private long observedRevision;
    private int[] observedPixels;
    private final String observationPrefix = UUID.randomUUID().toString();
    private int observationCounter;

    private static final class Snapshot {
        String packageName, fingerprint;
        int width, height, rotation, windowId;
        boolean password;
        JsonArray nodes = new JsonArray();
        final Map<String, String> paths = new HashMap<>();
        final Map<String, AgentNodeActionTargets.Node> actionNodes = new HashMap<>();
        final Map<String, JsonObject> nodeDetails = new HashMap<>();
        AgentFocusedTextInput.State focusedInput;
        boolean truncated;
    }

    public AndroidAgentEnvironment(AutoAccessibilityService service, String packages, boolean vision,
                                   ScriptExecuteContext session, AgentEngine.Control control) {
        this(service, packages, vision, session, control, false);
    }

    public AndroidAgentEnvironment(AutoAccessibilityService service, String packages, boolean vision,
                                   ScriptExecuteContext session, AgentEngine.Control control, boolean fullAccess) {
        this(service, packages, vision, session, control, fullAccess, message -> {});
    }

    public AndroidAgentEnvironment(AutoAccessibilityService service, String packages, boolean vision,
                                   ScriptExecuteContext session, AgentEngine.Control control, boolean fullAccess,
                                   java.util.function.Consumer<String> captureEvents) {
        this.service = service;
        this.vision = vision;
        this.session = session;
        this.control = control;
        this.fullAccess = fullAccess;
        this.captureEvents = captureEvents;
        this.allowed = new HashSet<>();
        for (String pkg : packages.split("[,;\\s]+")) if (!pkg.trim().isEmpty()) allowed.add(pkg.trim());
        if (!fullAccess && (allowed.isEmpty() || allowed.contains(service.getPackageName()))) {
            throw new IllegalArgumentException("请指定目标 App 包名，不能操作本应用");
        }
    }

    private void live() throws InterruptedException {
        if (closed || session.stopped || !Boolean.TRUE.equals(session.running)
                || Thread.currentThread().isInterrupted()) throw new InterruptedException();
    }

    private <T> T onMain(Callable<T> work) throws Exception {
        live();
        long revision = session.pauseRevision.get();
        FutureTask<T> task = new FutureTask<>(() -> {
            live();
            if (session.paused || revision != session.pauseRevision.get()) {
                throw new AgentEngine.AgentFailure("暂停后需重新观察");
            }
            return work.call();
        });
        main.post(task);
        try {
            while (true) {
                control.checkpoint();
                try { return task.get(100, TimeUnit.MILLISECONDS); }
                catch (TimeoutException ignored) { live(); }
                catch (ExecutionException e) {
                    if (e.getCause() instanceof Exception) throw (Exception) e.getCause();
                    throw new AgentEngine.AgentFailure("Android 操作异常");
                }
            }
        } finally {
            task.cancel(false);
            main.removeCallbacks(task);
        }
    }

    @Override public AgentEngine.Observation observe() throws Exception {
        Snapshot snapshot = onMain(this::snapshot);
        if (snapshot.password) throw new AgentEngine.AgentFailure("检测到密码输入界面，请人工接管");
        observed = snapshot;
        observedRevision = session.pauseRevision.get();
        String id = observationPrefix + "-" + (++observationCounter);
        JsonObject description = new JsonObject();
        description.addProperty("observation_id", id);
        description.addProperty("package", snapshot.packageName);
        description.addProperty("width", snapshot.width);
        description.addProperty("height", snapshot.height);
        description.add("allowed_apps", new Gson().toJsonTree(allowed));
        description.addProperty("app_scope", fullAccess ? "all_apps" : "allowlist");
        description.addProperty("execution_mode", fullAccess ? "full_access" : "step_approval");
        description.add("elements", snapshot.nodes);
        description.addProperty("ui_tree_empty", snapshot.nodes.size() == 0);
        description.addProperty("ui_tree_truncated", snapshot.truncated);
        JsonObject input = new JsonObject();
        input.addProperty("focused_supported", snapshot.focusedInput.supported);
        input.addProperty("focused_ready", snapshot.focusedInput.ready
                && canReadPackage(snapshot.packageName)
                && snapshot.packageName.equals(snapshot.focusedInput.packageName)
                && AgentFocusedTextInput.safeInputType(snapshot.focusedInput.inputType));
        input.addProperty("focused_package", snapshot.focusedInput.packageName);
        input.addProperty("focused_input_type", snapshot.focusedInput.inputType);
        description.add("input_capabilities", input);
        android.content.pm.ResolveInfo home = service.getPackageManager().resolveActivity(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
                android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
        if (home != null && home.activityInfo != null && !"android".equals(home.activityInfo.packageName)) {
            description.addProperty("on_phone_home_screen", home.activityInfo.packageName.equals(snapshot.packageName));
        }
        String image = null;
        observedPixels = null;
        if (vision && canReadPackage(snapshot.packageName)) {
            image = screenshot();
            // Never submit an old tree paired with an image acquired after pause/navigation/rotation.
            if (observedRevision != control.checkpoint()
                    || !sameGeometry(snapshot, onMain(this::snapshot))) {
                observedPixels = null;
                throw new AgentEngine.ObservationInvalidated();
            }
        }
        if (snapshot.nodes.size() == 0 && image == null && canReadPackage(snapshot.packageName)) {
            throw new AgentEngine.HandoffRequired("screen_unreadable", "当前 App 未暴露可用控件，且本次没有截图；请开启 Agent 截图模式，不能靠反复返回重进来寻找输入框");
        }
        return new AgentEngine.Observation(id, snapshot.fingerprint, description.toString(), image,
                snapshot.fingerprint + ":pixels=" + java.util.Arrays.hashCode(observedPixels));
    }

    private AccessibilityNodeInfo targetRoot() {
        // Ignore our own overlays. snapshot() separately applies the normal/Full Access read scope.
        List<AccessibilityWindowInfo> windows = service.getWindows();
        if (windows != null) {
            try {
                for (AccessibilityWindowInfo window : windows) {
                    if (window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                    AccessibilityNodeInfo root = window.getRoot();
                    if (root != null) {
                        if (!service.getPackageName().contentEquals(string(root.getPackageName()))) return root;
                        root.recycle();
                    }
                }
            } finally { for (AccessibilityWindowInfo window : windows) window.recycle(); }
        }
        return service.getRootInActiveWindow();
    }

    private Snapshot snapshot() throws Exception {
        Snapshot result = new Snapshot();
        DisplayMetrics metrics = new DisplayMetrics();
        WindowManager wm = (WindowManager) service.getSystemService(Context.WINDOW_SERVICE);
        if (wm == null) throw new AgentEngine.AgentFailure("无法获取屏幕信息");
        wm.getDefaultDisplay().getRealMetrics(metrics);
        result.width = metrics.widthPixels;
        result.height = metrics.heightPixels;
        result.rotation = wm.getDefaultDisplay().getRotation();
        AccessibilityNodeInfo root = targetRoot();
        result.packageName = root == null ? "" : string(root.getPackageName());
        result.windowId = root == null ? -1 : root.getWindowId();
        try {
            if (root != null && canReadPackage(result.packageName)) scan(root, "", result, 0, new int[]{0});
        } finally { if (root != null) root.recycle(); }
        selectObservationNodes(result);
        result.focusedInput = AgentFocusedTextInput.inspect(service);
        result.fingerprint = result.packageName + ":" + result.width + ":" + result.height + ":"
                + result.rotation + ":" + result.nodes + ":editor=" + result.focusedInput.ready
                + ":" + result.focusedInput.packageName + ":" + result.focusedInput.fieldId + ":" + result.focusedInput.inputType;
        return result;
    }

    private static void selectObservationNodes(Snapshot result) {
        List<JsonObject> candidates = new ArrayList<>();
        for (JsonElement item : result.nodes) candidates.add(item.getAsJsonObject());
        result.truncated = result.truncated || candidates.size() > 150;
        List<JsonObject> selected = AgentObservationSelector.select(candidates, 150);
        Map<String, String> originalPaths = new HashMap<>(result.paths);
        result.nodes = new JsonArray();
        result.paths.clear();
        for (JsonObject item : selected) {
            String path = originalPaths.get(item.get("id").getAsString());
            String id = "e" + result.nodes.size();
            item.addProperty("id", id);
            result.nodes.add(item);
            result.paths.put(id, path);
        }
    }

    private boolean canReadPackage(String packageName) {
        // Never upload the automation controller's own credentials/configuration overlays.
        return !packageName.isEmpty() && !service.getPackageName().equals(packageName)
                && (fullAccess || allowed.contains(packageName));
    }

    private void scan(AccessibilityNodeInfo node, String path, Snapshot result, int depth, int[] visited) {
        if (++visited[0] > 800 || depth > 32) { result.truncated = true; return; }
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        boolean click = supportsNodeAction(node, AccessibilityNodeInfo.ACTION_CLICK);
        boolean longClick = supportsNodeAction(node, AccessibilityNodeInfo.ACTION_LONG_CLICK);
        boolean setText = supportsNodeAction(node, AccessibilityNodeInfo.ACTION_SET_TEXT);
        result.actionNodes.put(path, new AgentNodeActionTargets.Node(path, string(node.getPackageName()),
                node.getWindowId(), bounds.left, bounds.top, bounds.right, bounds.bottom,
                node.isVisibleToUser(), node.isEnabled(), node.isPassword(), click, longClick));
        if (node.isVisibleToUser()) {
            if (node.isPassword()) result.password = true;
            String text = node.isPassword() ? "[password]" : string(node.getText());
            String desc = node.isPassword() ? "" : string(node.getContentDescription());
            if (!text.isEmpty() || !desc.isEmpty()
                    || click || longClick || setText || node.isFocused() || node.isEditable() || node.isScrollable()) {
                String id = "e" + result.nodes.size();
                JsonObject item = new JsonObject();
                item.addProperty("id", id);
                item.addProperty("text", truncate(text, 250));
                item.addProperty("description", truncate(desc, 250));
                item.addProperty("clickable", node.isClickable());
                item.addProperty("supports_click", click);
                item.addProperty("supports_long_click", longClick);
                item.addProperty("class", string(node.getClassName()));
                item.addProperty("resource_id", node.getViewIdResourceName());
                item.addProperty("editable", node.isEditable());
                item.addProperty("can_set_text", setText);
                item.addProperty("focused", node.isFocused());
                item.addProperty("enabled", node.isEnabled());
                item.addProperty("bounds", bounds.flattenToString());
                result.nodes.add(item);
                result.nodeDetails.put(path, item);
                result.paths.put(id, path);
            }
        }
        for (int i = 0; i < node.getChildCount() && visited[0] < 800; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                try { scan(child, path + "/" + i, result, depth + 1, visited); }
                finally { child.recycle(); }
            }
        }
    }

    private String screenshot() throws Exception {
        Mat mat = awaitFrame();
        Bitmap bitmap = null, resized = null;
        try {
            if (mat.empty()) throw new AgentEngine.AgentFailure("未取得录屏帧");
            bitmap = OpenCVHelper.getInstance().matToBitmap(mat);
            // Only scale, never crop or silently rotate coordinates.
            if (Math.abs(bitmap.getWidth() / (double) bitmap.getHeight()
                    - observed.width / (double) observed.height) > 0.08) {
                throw new AgentEngine.AgentFailure("截图与屏幕方向不一致，请等待录屏尺寸更新");
            }
            float scale = Math.min(1f, 1280f / Math.max(bitmap.getWidth(), bitmap.getHeight()));
            resized = Bitmap.createScaledBitmap(bitmap, Math.max(1, Math.round(bitmap.getWidth() * scale)),
                    Math.max(1, Math.round(bitmap.getHeight() * scale)), true);
            observedPixels = samplePixels(resized);
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            resized.compress(Bitmap.CompressFormat.JPEG, 75, output);
            return Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP);
        } finally {
            mat.release();
            if (resized != null && resized != bitmap) resized.recycle();
            if (bitmap != null) bitmap.recycle();
        }
    }

    @Override public boolean isFresh(AgentEngine.Observation observation) throws Exception {
        // Kept only for idle observation compatibility; never gates device execution.
        return !hasMeaningfulChange(observation);
    }

    private static boolean sameGeometry(Snapshot old, Snapshot current) {
        return old.width == current.width && old.height == current.height && old.rotation == current.rotation
                && old.windowId == current.windowId && old.packageName.equals(current.packageName);
    }

    private static boolean sameSceneContent(Snapshot old, Snapshot current) {
        return sameGeometry(old, current) && AgentScenePolicy.contentKey(old.nodes).equals(AgentScenePolicy.contentKey(current.nodes));
    }

    @Override public boolean hasMeaningfulChange(AgentEngine.Observation observation) throws Exception {
        Snapshot current = onMain(this::snapshot);
        if (!sameSceneContent(observed, current)) return true;
        if (observedPixels == null) return false;
        // Ignore focus/ID/bounds churn. Canvas-only chats still need pixel-based wake-up.
        Mat mat = awaitFrame(); Bitmap bitmap = null;
        try {
            bitmap = OpenCVHelper.getInstance().matToBitmap(mat);
            int[] pixels = samplePixels(bitmap); int changed = 0;
            for (int i = 0; i < pixels.length; i++) {
                int a = pixels[i], b = observedPixels[i];
                if (Math.abs(((a >> 16) & 255) - ((b >> 16) & 255))
                        + Math.abs(((a >> 8) & 255) - ((b >> 8) & 255)) + Math.abs((a & 255) - (b & 255)) > 60) changed++;
            }
            return changed >= pixels.length / 20;
        } finally { mat.release(); if (bitmap != null) bitmap.recycle(); }
    }

    private Mat awaitFrame() throws Exception {
        ScreenCaptureManager manager = ScreenCaptureManager.getInstance();
        AgentFrameAwaiter.Source<Mat> source = new AgentFrameAwaiter.Source<Mat>() {
            private String lastSize = "none";
            public boolean hasPermission() { return ScreenCapture.hasProjectionPermission(); }
            public boolean isRunning() { return manager.isRunning(); }
            public boolean start() { return ScreenCapture.prepareCaptureSession(); }
            public Mat poll() throws Exception {
                boolean geometryChanged = onMain(() -> {
                    DisplayMetrics metrics = new DisplayMetrics();
                    WindowManager wm = (WindowManager) service.getSystemService(Context.WINDOW_SERVICE);
                    if (wm == null) return false;
                    wm.getDefaultDisplay().getRealMetrics(metrics);
                    return metrics.widthPixels != observed.width || metrics.heightPixels != observed.height
                            || wm.getDefaultDisplay().getRotation() != observed.rotation;
                });
                if (geometryChanged || observedRevision != control.checkpoint()) throw new AgentEngine.ObservationInvalidated();
                return manager.getLatestAgentMat();
            }
            public boolean usable(Mat frame) {
                lastSize = frame.cols() + "x" + frame.rows();
                return !frame.empty() && Math.abs(frame.cols() / (double) frame.rows()
                        - observed.width / (double) observed.height) <= 0.08;
            }
            public void release(Mat frame) { frame.release(); }
            public String diagnostics() {
                return "expected_screen=" + observed.width + "x" + observed.height + ", last_frame=" + lastSize
                        + ", " + manager.frameDiagnostics();
            }
        };
        return new AgentFrameAwaiter<>(source, () -> { live(); return control.checkpoint(); },
                new AgentFrameAwaiter.Timing() {
                    public long nowMs() { return SystemClock.uptimeMillis(); }
                    public void sleep(long ms) throws InterruptedException { Thread.sleep(ms); }
                }, captureEvents).await(3000);
    }

    @Override public void recoverCapture() {
        boolean requested = ScreenCaptureManager.getInstance().requestAgentFrameRecovery();
        captureEvents.accept(requested ? "Agent 截图恢复：复用现有录屏会话更新采集 Surface，等待新帧；不重新申请权限"
                : "Agent 截图恢复：等待现有采集更新（恢复有冷却或会话已停止），不使用旧画面");
    }

    private static int[] samplePixels(Bitmap bitmap) {
        Bitmap sample = Bitmap.createScaledBitmap(bitmap, 64, 64, true);
        int[] pixels = new int[4096];
        sample.getPixels(pixels, 0, 64, 0, 0, 64, 64);
        if (sample != bitmap) sample.recycle();
        return pixels;
    }

    @Override public boolean requiresApproval(AgentEngine.Action action) {
        return AgentAccessPolicy.requiresApproval(action.tool, fullAccess);
    }

    @Override public boolean approve(AgentEngine.Action action) throws Exception {
        live();
        control.checkpoint();
        if (!requiresApproval(action)) return true;
        CompletableFuture<Boolean> decision = new CompletableFuture<>();
        onMain(() -> {
            Context themed = new ContextThemeWrapper(service, android.R.style.Theme_Material_Light_Dialog_Alert);
            String detail = action.description()
                    + (action.text == null ? "" : "\n输入：" + truncate(action.text, 300))
                    + (action.element_id == null ? "" : "\n目标控件：" + targetDescription(action.element_id))
                    + "\n\n仅在你确认目标和内容安全时允许。付款、发送、删除、授权请人工接管。";
            AlertDialog dialog = new AlertDialog.Builder(themed).setTitle("Agent 操作确认")
                    .setMessage(detail).setPositiveButton("允许这一步", (d, w) -> decision.complete(true))
                    .setNegativeButton("拒绝并结束", (d, w) -> decision.complete(false))
                    .setOnCancelListener(d -> decision.complete(false)).create();
            dialog.getWindow().setType(Build.VERSION.SDK_INT >= 26
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE);
            approval = dialog;
            dialog.show();
            return null;
        });
        try {
            while (true) {
                control.checkpoint();
                try { return decision.get(100, TimeUnit.MILLISECONDS); }
                catch (TimeoutException ignored) { live(); }
            }
        } finally {
            try {
                // A queued dismiss + fixed sleep races a busy main thread: Back may hit our dialog.
                onMain(() -> { dismissApprovalOnMain(); return null; });
                waitAware(250);
            } finally { dismissApproval(); }
        }
    }

    @Override public String execute(AgentEngine.Action action, AgentEngine.Observation observation) throws Exception {
        if ("wait".equals(action.tool)) {
            int durationMs = action.duration_ms == null ? 700 : action.duration_ms;
            waitAware(durationMs);
            return "已完成有效等待 " + durationMs + "ms（不含暂停时间）";
        }
        final AgentFocusedTextInput.Prepared focused = "input_text".equals(action.tool) && "focused".equals(action.target)
                ? AgentFocusedTextInput.prepare(observed.focusedInput, observed.packageName, action.text) : null;
        final boolean[] gesture = {false};
        final CompletableFuture<Boolean> gestureResult = new CompletableFuture<>();
        boolean accepted = onMain(() -> {
            if (observedRevision != session.pauseRevision.get()) throw new AgentActionExecutor.NotDispatched("paused", "暂停后动作已作废，未执行");
            Snapshot current = snapshot();
            if (!sameGeometry(observed, current)) {
                throw new AgentActionExecutor.NotDispatched("window_changed", "App、窗口或屏幕方向已切换；未派发动作，重新观察当前窗口");
            }
            if ("launch_app".equals(action.tool)) {
                if (!fullAccess && !allowed.contains(action.package_name)) throw new AgentEngine.AgentFailure("目标 App 不在允许列表");
                Intent intent = service.getPackageManager().getLaunchIntentForPackage(action.package_name);
                if (intent == null) throw new AgentActionExecutor.NotDispatched("app_not_found", "无法启动该 App，请检查包名及安装状态");
                service.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return true;
            }
            // Home navigates to the launcher; it does not expose or operate its contents.
            if ("home".equals(action.tool)) return service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME);
            if (!AgentAccessPolicy.canOperateForeground(action.tool, fullAccess, allowed.contains(observed.packageName))) {
                throw new AgentEngine.AgentFailure(
                    "当前 App【" + (observed.packageName.isEmpty() ? "无法识别" : observed.packageName)
                            + "】不在允许列表【" + String.join(", ", new java.util.TreeSet<>(allowed))
                            + "】；动作尚未发送。请在节点中加入目标 App 的实际包名，或先启动允许的 App。"
                            + ("back".equals(action.tool)
                            ? "需跨 App 返回可开启 Full Access；回到手机桌面请使用 home，而不是 back。" : ""));
            }
            if ("back".equals(action.tool)) return service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
            if ("input_text".equals(action.tool) && "focused".equals(action.target)) {
                if (!canReadPackage(observed.packageName)) throw new AgentEngine.HandoffRequired(
                        "input_out_of_scope", "当前焦点不在可操作的目标 App，未提交文本");
                AgentFocusedTextInput.commit(service, focused);
                captureEvents.accept("Agent 输入请求：焦点输入通道提交一次，字符数=" + action.text.length()
                        + "；未模拟回车、未点击发送，请依据新画面核对草稿");
                return true;
            }
            if (action.element_id != null && !action.element_id.isEmpty()) {
                String selectedPath = observed.paths.get(action.element_id);
                if (!AgentScenePolicy.sameIdentity(observed.nodeDetails.get(selectedPath), current.nodeDetails.get(selectedPath),
                        observed.actionNodes.get(selectedPath), current.actionNodes.get(selectedPath))) {
                    throw new AgentActionExecutor.NotDispatched("target_unavailable", "目标控件已失效、不可用或已指向不同对象；未派发动作");
                }
                String targetPath = selectedPath;
                if ("tap".equals(action.tool) || "long_press".equals(action.tool)) {
                    AgentNodeActionTargets.Resolution resolved = AgentNodeActionTargets.resolve(
                            current.actionNodes, selectedPath, "long_press".equals(action.tool));
                    if (resolved == null) throw new AgentActionExecutor.NotDispatched("unsupported_target", "控件 " + action.element_id
                            + " 不支持该动作，或附近没有同窗口、同 App 的安全可点击父控件；未发送点击请求");
                    targetPath = resolved.target.path;
                }
                AccessibilityNodeInfo node = resolvePath(targetPath);
                if (node == null) throw new AgentActionExecutor.NotDispatched("target_missing", "控件已失效，动作未执行");
                try {
                    if (node.isPassword() || !node.isVisibleToUser() || !node.isEnabled()) {
                        throw new AgentEngine.AgentFailure("控件不可操作或为密码输入框");
                    }
                    if ("input_text".equals(action.tool)) {
                        if (!supportsNodeAction(node, AccessibilityNodeInfo.ACTION_SET_TEXT)) {
                            throw new AgentActionExecutor.NotDispatched("input_unsupported", "目标不支持文本输入，未提交；请重新选择输入框或检查焦点输入能力");
                        }
                        Bundle args = new Bundle();
                        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, action.text);
                        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
                    }
                    if ("tap".equals(action.tool) || "long_press".equals(action.tool)) {
                        AgentNodeActionTargets.Node expected = current.actionNodes.get(targetPath);
                        if (expected == null || node.getWindowId() != expected.windowId
                                || !string(node.getPackageName()).equals(expected.packageName)) {
                            throw new AgentActionExecutor.NotDispatched("target_window_changed", "控件 " + action.element_id + " 不再属于目标窗口；未发送请求");
                        }
                        int requested = "tap".equals(action.tool) ? AccessibilityNodeInfo.ACTION_CLICK
                                : AccessibilityNodeInfo.ACTION_LONG_CLICK;
                        if (!supportsNodeAction(node, requested)) {
                            throw new AgentActionExecutor.NotDispatched("unsupported_target", "控件 " + action.element_id + " 的点击能力已变化；未发送请求");
                        }
                        boolean performed = node.performAction(requested);
                        if (!performed) throw new AgentEngine.AgentFailure("控件 " + action.element_id + " 的 "
                                + action.tool + " 请求返回 false（class=" + string(node.getClassName())
                                + "，clickable=" + node.isClickable() + "，longClickable=" + node.isLongClickable()
                                + "）；系统未确认执行，已停止且不会重放或盲目改用坐标");
                        return true;
                    }
                    throw new AgentEngine.AgentFailure("工具不接受控件参数");
                } finally { node.recycle(); }
            }
            if (!vision || observation.imageBase64 == null) throw new AgentActionExecutor.NotDispatched("vision_required", "坐标操作需要启用截图；请使用当前可用控件或请求用户开启截图");
            checkCoordinateTarget(pixel(action.x, observed.width), pixel(action.y, observed.height));
            if ("swipe".equals(action.tool)) {
                checkCoordinateTarget(pixel(action.end_x, observed.width), pixel(action.end_y, observed.height));
            }
            Path path = new Path();
            path.moveTo(pixel(action.x, observed.width), pixel(action.y, observed.height));
            int duration = "long_press".equals(action.tool) ? 700 : 100;
            if ("swipe".equals(action.tool)) {
                path.lineTo(pixel(action.end_x, observed.width), pixel(action.end_y, observed.height));
                duration = action.duration_ms == null ? 400 : Math.max(50, action.duration_ms);
            }
            gesture[0] = true;
            return service.dispatchGesture(new GestureDescription.Builder().addStroke(
                    new GestureDescription.StrokeDescription(path, 0, duration)).build(),
                    new AccessibilityService.GestureResultCallback() {
                        @Override public void onCompleted(GestureDescription d) { gestureResult.complete(true); }
                        @Override public void onCancelled(GestureDescription d) { gestureResult.complete(false); }
                    }, main);
        });
        if (gesture[0] && accepted) {
            long deadline = SystemClock.uptimeMillis() + 7000;
            while (!gestureResult.isDone()) {
                control.checkpoint();
                if (SystemClock.uptimeMillis() > deadline) throw new AgentEngine.AgentFailure("手势结果未知，停止；不会重放");
                Thread.sleep(50);
            }
            if (!gestureResult.get()) throw new AgentEngine.AgentFailure("手势被系统取消，停止；不会重放");
        }
        if (!accepted) throw new AgentEngine.AgentFailure("系统未接受动作，已停止；不会自动重试");
        String feedback = actionFeedback(action.tool, observation.fingerprint);
        captureEvents.accept("Agent 动作核验：" + feedback);
        return feedback;
    }

    private String actionFeedback(String tool, String before) throws Exception {
        return AgentActionVerifier.observe(before, () -> onMain(this::snapshot).fingerprint,
                () -> { live(); return control.checkpoint(); }, new AgentFrameAwaiter.Timing() {
                    public long nowMs() { return SystemClock.uptimeMillis(); }
                    public void sleep(long ms) throws InterruptedException { Thread.sleep(ms); }
                }, 1500).feedback(tool);
    }

    private AccessibilityNodeInfo resolvePath(String path) {
        if (path == null) return null;
        AccessibilityNodeInfo node = targetRoot();
        if (node == null) return null;
        for (String index : path.split("/")) {
            if (index.isEmpty()) continue;
            AccessibilityNodeInfo child = node.getChild(Integer.parseInt(index));
            node.recycle();
            node = child;
            if (node == null) break;
        }
        return node;
    }

    private static boolean supportsNodeAction(AccessibilityNodeInfo node, int requested) {
        for (AccessibilityNodeInfo.AccessibilityAction action : node.getActionList()) {
            if (action.getId() == requested) return true;
        }
        if (requested == AccessibilityNodeInfo.ACTION_CLICK) return node.isClickable();
        if (requested == AccessibilityNodeInfo.ACTION_LONG_CLICK) return node.isLongClickable();
        return requested == AccessibilityNodeInfo.ACTION_SET_TEXT && node.isEditable();
    }
    private void checkCoordinateTarget(float x, float y) throws Exception {
        // Some apps expose an empty root with zero bounds. Validate actual window bounds instead.
        List<AccessibilityWindowInfo> windows = service.getWindows();
        if (windows == null || windows.isEmpty()) throw new AgentEngine.AgentFailure("无法验证坐标窗口，请重启无障碍服务");
        try {
            // Windows are returned in descending Z order. Do not tap through unrelated overlays/keyboard.
            for (AccessibilityWindowInfo window : windows) {
                Rect bounds = new Rect();
                window.getBoundsInScreen(bounds);
                if (!bounds.contains((int) x, (int) y)) continue;
                AccessibilityNodeInfo target = window.getRoot();
                try {
                    if (window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION || target == null
                            || !canReadPackage(string(target.getPackageName()))) {
                        throw new AgentEngine.AgentFailure("坐标被其他窗口或键盘覆盖，请移开悬浮窗或使用控件操作");
                    }
                    return;
                } finally { if (target != null) target.recycle(); }
            }
            throw new AgentEngine.AgentFailure("坐标没有对应的允许应用窗口");
        } finally { for (AccessibilityWindowInfo window : windows) window.recycle(); }
    }
    private String targetDescription(String id) {
        if (observed == null || id == null) return "无";
        for (JsonElement element : observed.nodes) {
            JsonObject item = element.getAsJsonObject();
            if (id.equals(item.get("id").getAsString())) return item.toString();
        }
        return "控件不可用";
    }
    private void waitAware(long ms) throws Exception {
        long remaining = ms;
        while (remaining > 0) {
            control.checkpoint();
            long start = SystemClock.uptimeMillis();
            Thread.sleep(Math.min(50, remaining));
            remaining -= SystemClock.uptimeMillis() - start;
        }
    }
    private static float pixel(Double value, int size) { return (float) (value * (size - 1)); }
    private static String string(CharSequence value) { return value == null ? "" : value.toString(); }
    private static String truncate(String value, int limit) { return value.length() <= limit ? value : value.substring(0, limit); }
    private void dismissApproval() {
        main.post(this::dismissApprovalOnMain);
    }
    private void dismissApprovalOnMain() {
        AlertDialog dialog = approval;
        approval = null;
        if (dialog != null) dialog.dismiss();
    }
    @Override public void close() { closed = true; dismissApproval(); }
}
