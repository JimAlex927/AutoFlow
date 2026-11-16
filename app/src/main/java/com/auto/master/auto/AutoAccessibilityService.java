package com.auto.master.auto;


import static android.view.View.VISIBLE;


import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.animation.TimeAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.Surface;
import android.view.View;
import android.view.ViewPropertyAnimator;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;

import androidx.annotation.NonNull;
import androidx.core.util.Consumer;

import com.auto.master.utils.RuntimeDisplayConfig;
import com.auto.master.utils.SystemRuntimeConfig;

import java.util.List;
import java.util.ArrayList;
import java.util.Comparator;

public class AutoAccessibilityService extends AccessibilityService {
    private static final long CLICK_GESTURE_DURATION_MS = 16L;
    private static final long CLICK_RETRY_DELAY_MS = 500L;
    private static final long MIN_STROKE_DURATION_MS = 16L;

    private static final String TAG = "AutoAccService";
    private static volatile AutoAccessibilityService sInstance;
    private final java.util.concurrent.atomic.AtomicLong agentInputRevision = new java.util.concurrent.atomic.AtomicLong();

    public long getAgentInputRevision() { return agentInputRevision.get(); }
    public void advanceAgentInputRevision() { agentInputRevision.incrementAndGet(); }

    @androidx.annotation.RequiresApi(33)
    @Override public android.accessibilityservice.InputMethod onCreateInputMethod() {
        return com.auto.master.agent.AgentFocusedTextInput.createInputMethod(this);
    }

    private static int runtimeGestureColorWithFallbackAlpha(int fallbackAlpha) {
        int color = RuntimeDisplayConfig.GESTURE_STROKE_COLOR;
        if ((color & 0xFF000000) == 0) {
            color |= (fallbackAlpha & 0xFF) << 24;
        }
        return color;
    }

    // 新增一个独立的轨迹展示 overlay（内部类或单独类都可以，这里用内部类简化）
    private GestureTrailOverlay gestureTrailOverlay = null;



    // 内部类：专门用于绘制轨迹动画的 View
    private static class GestureTrailOverlay extends View {
        private final Paint paint = new Paint();
        private final Path drawPath = new Path();
        private boolean isAnimating = false;
        private final TimeAnimator frameAnimator = new TimeAnimator();
        private final Consumer<GestureTrailOverlay> finishedCallback;
        private long elapsedMs = 0L;

        // 压缩时间线：每个 stroke 独立的动画区间，抹掉 stroke 间的空闲间隔
        private static class Segment {
            final List<GestureOverlayView.PointF> points;
            final long animStart; // 在压缩时间线上的开始时刻
            final long animEnd;   // 在压缩时间线上的结束时刻
            Segment(List<GestureOverlayView.PointF> p, long s, long e) {
                points = p; animStart = s; animEnd = e;
            }
        }
        private final List<Segment> segments = new ArrayList<>();
        private final long compressedDuration;

        public GestureTrailOverlay(Context context,
                                   GestureOverlayView.GestureNode node,
                                   Consumer<GestureTrailOverlay> finishedCallback) {
            super(context);
            this.finishedCallback = finishedCallback;
            setBackgroundColor(Color.TRANSPARENT);
            setLayerType(LAYER_TYPE_HARDWARE, null);

            paint.setColor(runtimeGestureColorWithFallbackAlpha(0xCC));
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(28f);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setAntiAlias(true);

            // 时间线策略：
            //   保留 stroke 间的真实相对间隔（relativeStartTime 已编码了步间等待），
            //   但截止在最后一步结束，去掉末尾的 idle timeout 空白
            long lastEnd = 1L;
            if (node != null && node.strokes != null) {
                for (GestureOverlayView.GestureStroke s : node.strokes) {
                    if (s == null || s.points == null || s.points.size() < 2) continue;
                    long strokeStart = Math.max(0L, s.relativeStartTime);
                    long strokeEnd = strokeStart + Math.max(80L, s.duration);
                    segments.add(new Segment(s.points, strokeStart, strokeEnd));
                    if (strokeEnd > lastEnd) lastEnd = strokeEnd;
                }
            }
            compressedDuration = lastEnd; // 只到最后一步结束，不含末尾 idle
            frameAnimator.setTimeListener((animation, totalTime, deltaTime) -> {
                if (!isAnimating) {
                    return;
                }
                elapsedMs = totalTime;
                if (elapsedMs >= compressedDuration) {
                    isAnimating = false;
                    animation.cancel();
                    invalidate();
                    if (finishedCallback != null) {
                        finishedCallback.accept(this);
                    }
                    return;
                }
                invalidate();
            });
        }

        public void startAnimation() {
            if (isAnimating) return;
            stopAnimation();
            isAnimating = true;
            elapsedMs = 0L;
            invalidate();
            frameAnimator.start();
        }

        public void stopAnimation() {
            isAnimating = false;
            if (frameAnimator.isStarted()) {
                frameAnimator.cancel();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (!isAnimating || segments.isEmpty()) return;
            paint.setColor(runtimeGestureColorWithFallbackAlpha(0xCC));
            long elapsed = elapsedMs;

            for (Segment seg : segments) {
                if (elapsed < seg.animStart) continue; // 这步还没到
                if (elapsed >= seg.animEnd) continue;  // 这步已画完，清除（不保留残影）
                float strokeProgress = Math.min(1f,
                        (float)(elapsed - seg.animStart) / (seg.animEnd - seg.animStart));
                List<GestureOverlayView.PointF> points = seg.points;
                drawPath.reset();
                drawPath.moveTo(points.get(0).x, points.get(0).y);
                int targetIndex = Math.min(
                        (int)(strokeProgress * (points.size() - 1)),
                        points.size() - 1);
                for (int i = 1; i <= targetIndex; i++) {
                    drawPath.lineTo(points.get(i).x, points.get(i).y);
                }
                canvas.drawPath(drawPath, paint);
            }
        }

        @Override
        protected void onDetachedFromWindow() {
            stopAnimation();
            super.onDetachedFromWindow();
        }
    }

    // 在 onServiceConnected 或需要时初始化 handler（如果你还没）
    private Handler mainHandler = new Handler(Looper.getMainLooper());



    // 独立的方法：展示手势轨迹动画
    public void showGestureTrail(GestureOverlayView.GestureNode node) {
        if (node == null || node.strokes == null || node.strokes.isEmpty()) {
            Log.w(TAG, "无效的手势节点，无法展示轨迹");
            return;
        }

        mainHandler.post(() -> {
            WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
            if (wm == null) {
                Log.e(TAG, "WindowManager 为 null，无法展示轨迹");
                return;
            }

            // 如果已有，先移除旧的（避免叠加）
            if (gestureTrailOverlay != null) {
                gestureTrailOverlay.stopAnimation();
                try {
                    wm.removeView(gestureTrailOverlay);
                } catch (Exception ignored) {}
                gestureTrailOverlay = null;
            }

            // 创建新的轨迹 overlay
            gestureTrailOverlay = new GestureTrailOverlay(this, node, this::removeGestureTrailOverlay);

            WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                            ? WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                            : WindowManager.LayoutParams.TYPE_PHONE,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT
            );

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            }

            try {
                wm.addView(gestureTrailOverlay, params);
                Log.d(TAG, "轨迹 overlay 已添加");
                gestureTrailOverlay.startAnimation();
            } catch (Exception e) {
                Log.e(TAG, "添加轨迹 overlay 失败", e);
                gestureTrailOverlay.stopAnimation();
                gestureTrailOverlay = null;
            }
        });
    }

    private void removeGestureTrailOverlay(GestureTrailOverlay overlay) {
        if (overlay == null) {
            return;
        }
        overlay.stopAnimation();
        WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        if (wm != null && overlay.getParent() != null) {
            try {
                wm.removeView(overlay);
            } catch (Exception ignored) {
            }
        }
        if (gestureTrailOverlay == overlay) {
            gestureTrailOverlay = null;
        }
    }

    /**
     * 获取当前设备的物理旋转方向（0, 90, 180, 270）
     *
     * @param context 必须是非空的 Context（推荐 ApplicationContext）
     * @return Surface.ROTATION_0 / 90 / 180 / 270
     *         如果获取失败，默认返回 ROTATION_0（竖屏）
     */
    public static int getCurrentPhysicalRotation(@NonNull Context context) {
        if (context == null) {
            Log.w(TAG, "Context 为 null，无法获取旋转方向，默认返回竖屏");
            return Surface.ROTATION_0;
        }

        try {
            WindowManager wm = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
            if (wm == null) {
                Log.w(TAG, "WindowManager 为 null，默认返回竖屏");
                return Surface.ROTATION_0;
            }

            Display display = wm.getDefaultDisplay();
            if (display == null) {
                Log.w(TAG, "Default Display 为 null，默认返回竖屏");
                return Surface.ROTATION_0;
            }

            int rotation = display.getRotation();
            Log.v(TAG, "当前物理旋转方向: " + rotationToString(rotation));  // 可选：调试时打开
            return rotation;

        } catch (SecurityException e) {
            // 权限问题（极少见，但 Android 11+ 有可能）
            Log.w(TAG, "获取旋转方向缺少权限，默认返回竖屏", e);
            return Surface.ROTATION_0;
        } catch (Exception e) {
            // 其他异常（比如 display 已释放、系统服务异常）
            Log.w(TAG, "获取旋转方向异常，默认返回竖屏", e);
            return Surface.ROTATION_0;
        }
    }

    /**
     * 可选辅助方法：把旋转角度转成人类可读的字符串（调试用）
     */
    private static String rotationToString(int rotation) {
        switch (rotation) {
            case Surface.ROTATION_0:   return "竖屏 (0°)";
            case Surface.ROTATION_90:  return "横屏 Home右 (90°)";
            case Surface.ROTATION_180: return "倒竖屏 (180°)";
            case Surface.ROTATION_270: return "横屏 Home左 (270°)";
            default:                   return "未知 (" + rotation + ")";
        }
    }

    //手势录制
    private GestureOverlayView gestureOverlay;

    public void startGestureRecording(GestureOverlayView.OnGestureRecordedListener listener) {
        startGestureRecording(listener, SystemRuntimeConfig.load(this).gestureRecordIdleFinishMs);
    }

    public void startGestureRecording(GestureOverlayView.OnGestureRecordedListener listener,
                                      long idleFinishDelayMs) {
        WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        if (wm == null) return;

        // 每次都新建，避免任何残留
        // 只在确实有实例时才停止
        if (gestureOverlay != null) {
            stopGestureRecording();
        }

        if (gestureOverlay == null) {
            // 第一次创建
            gestureOverlay = new GestureOverlayView(this);
            gestureOverlay.resetForRecording(idleFinishDelayMs);
            
            // 获取实际屏幕尺寸（使用 getRealMetrics，兼容横竖屏和修改分辨率）
            android.util.DisplayMetrics metrics = new android.util.DisplayMetrics();
            wm.getDefaultDisplay().getRealMetrics(metrics);
            
            // 添加到窗口（参考 SelectionOverlayView 的配置）
            WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ?
                            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY :
                            WindowManager.LayoutParams.TYPE_PHONE,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT
            );
            
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            }
            
            wm.addView(gestureOverlay, params);
        } else {
            // 已有实例 → 重置状态 + 重新显示
            gestureOverlay.resetForRecording(idleFinishDelayMs);
        }

        gestureOverlay.setOnGestureRecordedListener(listener);
        gestureOverlay.setVisibility(VISIBLE);

        gestureOverlay.post(() -> {
            gestureOverlay.invalidate();
            gestureOverlay.maskView.invalidate(); // 强制遮罩子 View 重绘
            Log.d(TAG, "手势录制遮罩已启动");
        });
    }

    public void startGestureRecording(GestureOverlayView.OnGestureRecordedListener doneListener,
                                       GestureOverlayView.OnStrokeGroupCompletedListener perStrokeListener) {
        startGestureRecording(doneListener);
        if (gestureOverlay != null && perStrokeListener != null) {
            gestureOverlay.setOnStrokeGroupCompletedListener(perStrokeListener);
        }
    }

    // 同时控制 idleFinishDelayMs 和 per-stroke 监听器
    public void startGestureRecording(GestureOverlayView.OnGestureRecordedListener doneListener,
                                       long idleFinishDelayMs,
                                       GestureOverlayView.OnStrokeGroupCompletedListener perStrokeListener) {
        startGestureRecording(doneListener, idleFinishDelayMs);
        if (gestureOverlay != null && perStrokeListener != null) {
            gestureOverlay.setOnStrokeGroupCompletedListener(perStrokeListener);
        }
    }

    public void setGestureOverlayInteractive(boolean interactive) {
        if (gestureOverlay == null) return;
        WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        if (wm == null) return;
        try {
            WindowManager.LayoutParams lp = (WindowManager.LayoutParams) gestureOverlay.getLayoutParams();
            if (interactive) {
                lp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            } else {
                lp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            }
            wm.updateViewLayout(gestureOverlay, lp);
        } catch (Exception e) {
            Log.e(TAG, "setGestureOverlayInteractive failed", e);
        }
    }

    public void stopGestureRecording() {
        if (gestureOverlay != null) {
            WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
            wm.removeView(gestureOverlay);
            gestureOverlay = null;
        }
    }

    // Handler 用于延迟检查（参考 GestureMultiGestureOption 代码）
    private final Handler gestureHandler = new Handler(Looper.getMainLooper());
    private static final int GESTURE_RETRY_DELAY = 1200; // 延迟检查时间
    private static final int GESTURE_TIMEOUT_MSG = 1002303; // 消息标识

    private final class GestureRetryController {
        private final GestureOverlayView.GestureNode gestureNode;
        private final Runnable onSuccess;
        private final Runnable onFail;
        private final int maxRetry;
        private int activeAttempt = 0;
        private boolean finished = false;
        private Runnable pendingRetry;

        GestureRetryController(GestureOverlayView.GestureNode gestureNode,
                               Runnable onSuccess,
                               Runnable onFail,
                               int maxRetry) {
            this.gestureNode = gestureNode;
            this.onSuccess = onSuccess;
            this.onFail = onFail;
            this.maxRetry = Math.max(0, maxRetry);
        }

        void start() {
            dispatchNextAttempt();
        }

        private void dispatchNextAttempt() {
            if (finished) {
                return;
            }
            clearPendingRetry();
            activeAttempt++;
            final int attemptNumber = activeAttempt;
            if (attemptNumber > 1) {
                Log.d(TAG, "手势开始第 " + attemptNumber + " 次尝试，额外重试 "
                        + (attemptNumber - 1) + "/" + maxRetry);
            }
            showGestureTrail(gestureNode);
            try {
                dispatchGestureSequence(gestureNode, success -> {
                    if (success) {
                        handleCompleted(attemptNumber);
                    } else {
                        handleCancelled(attemptNumber);
                    }
                });
            } catch (Exception e) {
                Log.w(TAG, "手势派发失败", e);
                handleCancelled(attemptNumber);
            }
        }

        private void handleCompleted(int attemptNumber) {
            if (finished || attemptNumber != activeAttempt) {
                return;
            }
            finished = true;
            clearPendingRetry();
            Log.d(TAG, "手势执行完成，最终成功于第 " + attemptNumber + " 次尝试");
            if (onSuccess != null) {
                onSuccess.run();
            }
        }

        private void handleCancelled(int attemptNumber) {
            if (finished || attemptNumber != activeAttempt) {
                return;
            }
            if (pendingRetry != null) {
                return;
            }
            Log.w(TAG, "手势第 " + attemptNumber + " 次尝试被取消，准备延迟检查...");
            pendingRetry = () -> {
                if (finished || attemptNumber != activeAttempt) {
                    clearPendingRetry();
                    return;
                }
                if (attemptNumber > maxRetry) {
                    finished = true;
                    clearPendingRetry();
                    Log.e(TAG, "手势执行失败，已达最大重试次数 " + maxRetry);
                    if (onFail != null) {
                        onFail.run();
                    }
                    return;
                }
                clearPendingRetry();
                dispatchNextAttempt();
            };
            gestureHandler.postDelayed(pendingRetry, GESTURE_RETRY_DELAY);
        }

        private void clearPendingRetry() {
            if (pendingRetry != null) {
                gestureHandler.removeCallbacks(pendingRetry);
                pendingRetry = null;
            }
        }
    }

    private final class ClickRetryController {
        private final GestureDescription gestureDesc;
        private final int clickX;
        private final int clickY;
        private final Runnable onSuccess;
        private final Runnable onFail;
        private final int maxRetry;
        private int activeAttempt = 0;
        private boolean finished = false;
        private Runnable pendingRetry;

        ClickRetryController(GestureDescription gestureDesc,
                             int clickX,
                             int clickY,
                             Runnable onSuccess,
                             Runnable onFail,
                             int maxRetry) {
            this.gestureDesc = gestureDesc;
            this.clickX = clickX;
            this.clickY = clickY;
            this.onSuccess = onSuccess;
            this.onFail = onFail;
            this.maxRetry = Math.max(0, maxRetry);
        }

        void start() {
            dispatchNextAttempt();
        }

        private void dispatchNextAttempt() {
            if (finished) {
                return;
            }
            clearPendingRetry();
            activeAttempt++;
            final int attemptNumber = activeAttempt;
            if (attemptNumber > 1) {
                Log.d(TAG, "点击开始第 " + attemptNumber + " 次尝试，额外重试 "
                        + (attemptNumber - 1) + "/" + maxRetry);
                showClickFeedback(clickX, clickY, 220);
            }
            try {
                boolean accepted = dispatchGesture(gestureDesc, new GestureResultCallback() {
                    @Override
                    public void onCompleted(GestureDescription gestureDescription) {
                        super.onCompleted(gestureDescription);
                        handleCompleted(attemptNumber);
                    }

                    @Override
                    public void onCancelled(GestureDescription gestureDescription) {
                        super.onCancelled(gestureDescription);
                        handleCancelled(attemptNumber);
                    }
                }, null);
                if (!accepted) {
                    handleCancelled(attemptNumber);
                }
            } catch (Exception e) {
                Log.w(TAG, "点击派发失败", e);
                handleCancelled(attemptNumber);
            }
        }

        private void handleCompleted(int attemptNumber) {
            if (finished || attemptNumber != activeAttempt) {
                return;
            }
            finished = true;
            clearPendingRetry();
            if (onSuccess != null) {
                onSuccess.run();
            }
        }

        private void handleCancelled(int attemptNumber) {
            if (finished || attemptNumber != activeAttempt) {
                return;
            }
            if (pendingRetry != null) {
                return;
            }
            pendingRetry = () -> {
                if (finished || attemptNumber != activeAttempt) {
                    clearPendingRetry();
                    return;
                }
                if (attemptNumber > maxRetry) {
                    finished = true;
                    clearPendingRetry();
                    if (onFail != null) {
                        onFail.run();
                    }
                    return;
                }
                clearPendingRetry();
                dispatchNextAttempt();
            };
            mainHandler.postDelayed(pendingRetry, CLICK_RETRY_DELAY_MS);
        }

        private void clearPendingRetry() {
            if (pendingRetry != null) {
                mainHandler.removeCallbacks(pendingRetry);
                pendingRetry = null;
            }
        }
    }

    /**
     * 回放手势 - 带重试机制的优化版本
     * 参考 GestureMultiGestureOption 实现
     * 
     * @param node 手势节点
     * @param onSuccess 成功回调
     * @param onFail 失败回调（所有重试都失败后）
     * @param maxRetry 最大重试次数
     */
    public void replayGestureWithRetry(GestureOverlayView.GestureNode node,
                                       Runnable onSuccess,
                                       Runnable onFail,
                                       int maxRetry) {
        new GestureRetryController(node, onSuccess, onFail, maxRetry).start();
    }

    public boolean clickWithRetry(int x,
                                  int y,
                                  Runnable onDone,
                                  Runnable onFail,
                                  int maxRetry) {
        Path path = new Path();
        path.moveTo(x, y);

        GestureDescription gd = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0, CLICK_GESTURE_DURATION_MS))
                .build();

        new ClickRetryController(gd, x, y, onDone, onFail, maxRetry).start();
        return true;
    }

    /**
     * 简化版回放手势（兼容旧接口）
     */
    public void replayGesture(GestureOverlayView.GestureNode node,
                              Consumer<Boolean> resultCallback) {
        dispatchGestureSequence(node, success -> {
            Log.d(TAG, success ? "手势回放完成" : "手势回放取消");
            if (resultCallback != null) {
                resultCallback.accept(success);
            }
        });
    }

    private void dispatchGestureSequence(GestureOverlayView.GestureNode node,
                                         Consumer<Boolean> resultCallback) {
        List<PlaybackStroke> strokes = buildPlaybackStrokes(node);
        if (strokes.isEmpty()) {
            if (resultCallback != null) {
                resultCallback.accept(false);
            }
            return;
        }
        dispatchGestureBatch(strokes, 0, resultCallback);
    }

    private void dispatchGestureBatch(List<PlaybackStroke> strokes,
                                      int startIndex,
                                      Consumer<Boolean> resultCallback) {
        if (startIndex >= strokes.size()) {
            if (resultCallback != null) {
                resultCallback.accept(true);
            }
            return;
        }

        int maxStrokeCount = Math.max(1, Math.min(8, GestureDescription.getMaxStrokeCount()));
        long maxGestureDuration = Math.max(MIN_STROKE_DURATION_MS, GestureDescription.getMaxGestureDuration());
        long batchStart = strokes.get(startIndex).startTime;
        int endIndex = startIndex;
        while (endIndex < strokes.size() && endIndex - startIndex < maxStrokeCount) {
            PlaybackStroke stroke = strokes.get(endIndex);
            long relativeEnd = stroke.startTime - batchStart + stroke.duration;
            if (endIndex > startIndex && relativeEnd > maxGestureDuration) {
                break;
            }
            endIndex++;
        }
        if (endIndex == startIndex) {
            endIndex = startIndex + 1;
        }

        try {
            GestureDescription gestureDescription =
                    buildGestureDescription(strokes, startIndex, endIndex, batchStart, maxGestureDuration);
            final int nextIndex = endIndex;
            boolean accepted = dispatchGesture(gestureDescription, new GestureResultCallback() {
                @Override
                public void onCompleted(GestureDescription gestureDescription) {
                    super.onCompleted(gestureDescription);
                    if (nextIndex >= strokes.size()) {
                        if (resultCallback != null) {
                            resultCallback.accept(true);
                        }
                        return;
                    }
                    long previousEnd = strokes.get(nextIndex - 1).endTime();
                    long nextStart = strokes.get(nextIndex).startTime;
                    long delay = Math.max(0L, nextStart - previousEnd);
                    gestureHandler.postDelayed(() ->
                            dispatchGestureBatch(strokes, nextIndex, resultCallback), delay);
                }

                @Override
                public void onCancelled(GestureDescription gestureDescription) {
                    super.onCancelled(gestureDescription);
                    if (resultCallback != null) {
                        resultCallback.accept(false);
                    }
                }
            }, null);
            if (!accepted && resultCallback != null) {
                resultCallback.accept(false);
            }
        } catch (Exception e) {
            Log.w(TAG, "构建或派发手势批次失败", e);
            if (resultCallback != null) {
                resultCallback.accept(false);
            }
        }
    }

    private GestureDescription buildGestureDescription(List<PlaybackStroke> strokes,
                                                      int startIndex,
                                                      int endIndex,
                                                      long batchStart,
                                                      long maxGestureDuration) {
        GestureDescription.Builder builder = new GestureDescription.Builder();
        for (int i = startIndex; i < endIndex; i++) {
            PlaybackStroke stroke = strokes.get(i);
            long relativeStart = Math.max(0L, stroke.startTime - batchStart);
            long duration = Math.max(MIN_STROKE_DURATION_MS,
                    Math.min(stroke.duration, maxGestureDuration - relativeStart));
            builder.addStroke(new GestureDescription.StrokeDescription(
                    stroke.path,
                    relativeStart,
                    duration));
        }
        return builder.build();
    }

    private List<PlaybackStroke> buildPlaybackStrokes(GestureOverlayView.GestureNode node) {
        List<PlaybackStroke> out = new ArrayList<>();
        if (node == null || node.strokes == null) {
            return out;
        }
        Point displaySize = getCurrentDisplaySize();
        for (GestureOverlayView.GestureStroke stroke : node.strokes) {
            if (stroke == null || stroke.points == null || stroke.points.isEmpty()) {
                continue;
            }
            Path path = new Path();
            GestureOverlayView.PointF first = stroke.points.get(0);
            path.moveTo(clampCoordinate(first.x, displaySize.x), clampCoordinate(first.y, displaySize.y));
            for (int i = 1; i < stroke.points.size(); i++) {
                GestureOverlayView.PointF point = stroke.points.get(i);
                path.lineTo(clampCoordinate(point.x, displaySize.x), clampCoordinate(point.y, displaySize.y));
            }
            long start = Math.max(0L, stroke.relativeStartTime);
            long duration = stroke.duration > 0L
                    ? stroke.duration
                    : Math.max(MIN_STROKE_DURATION_MS, node.duration - start);
            out.add(new PlaybackStroke(path, start, Math.max(MIN_STROKE_DURATION_MS, duration)));
        }
        out.sort(Comparator.comparingLong(s -> s.startTime));
        return out;
    }

    private Point getCurrentDisplaySize() {
        Point point = new Point(0, 0);
        try {
            WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
            if (wm != null) {
                Display display = wm.getDefaultDisplay();
                if (display != null) {
                    display.getRealSize(point);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "获取屏幕尺寸失败，跳过坐标裁剪", e);
        }
        return point;
    }

    private float clampCoordinate(float value, int maxExclusive) {
        if (maxExclusive <= 1) {
            return value;
        }
        return Math.max(0f, Math.min(value, maxExclusive - 1f));
    }

    private static final class PlaybackStroke {
        final Path path;
        final long startTime;
        final long duration;

        PlaybackStroke(Path path, long startTime, long duration) {
            this.path = path;
            this.startTime = startTime;
            this.duration = duration;
        }

        long endTime() {
            return startTime + duration;
        }
    }

    public static boolean isConnected() {
        return sInstance != null;
    }

    public static AutoAccessibilityService get() {
        return sInstance;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // 这里不强依赖事件；你后续可以在这里做窗口变化监听、节点缓存等
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        sInstance = this;
        if (Build.VERSION.SDK_INT >= 33) {
            android.accessibilityservice.AccessibilityServiceInfo info = getServiceInfo();
            if (info != null) {
                info.flags |= android.accessibilityservice.AccessibilityServiceInfo.FLAG_INPUT_METHOD_EDITOR;
                setServiceInfo(info);
            }
        }
        Log.d(TAG, "Service connected");
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        mainHandler.removeCallbacks(hideRectFeedbackRunnable);
        if (gestureTrailOverlay != null) {
            removeGestureTrailOverlay(gestureTrailOverlay);
        }
        if (rectFeedbackView != null) {
            try {
                WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
                if (wm != null) {
                    wm.removeView(rectFeedbackView);
                }
            } catch (Exception ignored) {
            }
            rectFeedbackView = null;
            rectFeedbackParams = null;
        }
        sInstance = null;
        Log.d(TAG, "Service destroyed");
    }

    // 在 AutoAccessibilityService.java

    // 复用的 Paint 对象，避免每次 onDraw 都创建
    private static final Paint CIRCLE_FEEDBACK_PAINT = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint RECT_FEEDBACK_FILL_PAINT = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint RECT_FEEDBACK_BORDER_PAINT = new Paint(Paint.ANTI_ALIAS_FLAG);
    private RectFeedbackView rectFeedbackView;
    private WindowManager.LayoutParams rectFeedbackParams;
    private final Runnable hideRectFeedbackRunnable = () -> {
        if (rectFeedbackView != null) {
            rectFeedbackView.setVisibility(View.GONE);
        }
    };
    
    static {
        RECT_FEEDBACK_FILL_PAINT.setStyle(Paint.Style.FILL);
        RECT_FEEDBACK_BORDER_PAINT.setStyle(Paint.Style.STROKE);
    }

    private static class RectFeedbackView extends View {
        private int fillColor = Color.TRANSPARENT;
        private int borderColor = Color.TRANSPARENT;
        private int borderWidthPx = 0;

        RectFeedbackView(Context context) {
            super(context);
            setBackgroundColor(Color.TRANSPARENT);
            setVisibility(View.GONE);
        }

        void updateStyle(int fillColor, int borderColor, int borderWidthPx) {
            this.fillColor = fillColor;
            this.borderColor = borderColor;
            this.borderWidthPx = borderWidthPx;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);

            if (fillColor != Color.TRANSPARENT) {
                RECT_FEEDBACK_FILL_PAINT.setColor(fillColor);
                canvas.drawRect(0, 0, getWidth(), getHeight(), RECT_FEEDBACK_FILL_PAINT);
            }

            if (borderWidthPx > 0 && borderColor != Color.TRANSPARENT) {
                RECT_FEEDBACK_BORDER_PAINT.setColor(borderColor);
                RECT_FEEDBACK_BORDER_PAINT.setStrokeWidth(borderWidthPx);
                canvas.drawRect(
                        borderWidthPx / 2f,
                        borderWidthPx / 2f,
                        getWidth() - borderWidthPx / 2f,
                        getHeight() - borderWidthPx / 2f,
                        RECT_FEEDBACK_BORDER_PAINT
                );
            }
        }
    }

    private void ensureRectFeedbackView(WindowManager wm) {
        if (wm == null || rectFeedbackView != null) {
            return;
        }

        rectFeedbackView = new RectFeedbackView(this);

        int windowType;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            windowType = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY;
        } else {
            windowType = WindowManager.LayoutParams.TYPE_TOAST;
        }

        rectFeedbackParams = new WindowManager.LayoutParams(
                1,
                1,
                windowType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
        );
        rectFeedbackParams.gravity = Gravity.TOP | Gravity.START;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            rectFeedbackParams.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }

        try {
            wm.addView(rectFeedbackView, rectFeedbackParams);
        } catch (Exception e) {
            Log.w(TAG, "添加可复用矩形反馈失败", e);
            rectFeedbackView = null;
            rectFeedbackParams = null;
        }
    }

    /**
     * 在 x,y 展示一个圆圈 并延迟删除（优化版）
     * 使用静态 Paint 对象避免频繁 GC
     * @param x
     * @param y
     * @param visibleDurationMs
     */
    public void showClickFeedback(int x, int y, long visibleDurationMs) {
        if (!isConnected()) return;

        final Context ctx = this;
        final WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        if (wm == null) return;

        // 小圆圈大小（dp）
        final int diameterDp = 7;
        final float density = ctx.getResources().getDisplayMetrics().density;
        final int diameterPx = (int) (diameterDp * density + 0.5f);

        // 创建圆形 View - 使用静态 Paint
        View dot = new View(ctx) {
            @Override
            protected void onDraw(Canvas canvas) {
                super.onDraw(canvas);
                // 使用静态 Paint，避免每次 new Paint()
                CIRCLE_FEEDBACK_PAINT.setColor(runtimeGestureColorWithFallbackAlpha(0x88));
                canvas.drawCircle(getWidth() / 2f, getHeight() / 2f, getWidth() / 2f, CIRCLE_FEEDBACK_PAINT);
            }
        };
        dot.setBackgroundColor(Color.TRANSPARENT);

        int type;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY;
        } else {
            type = WindowManager.LayoutParams.TYPE_TOAST;
        }

        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                diameterPx,
                diameterPx,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
        );

        params.gravity = android.view.Gravity.TOP | android.view.Gravity.START;
        params.x = x - diameterPx / 2;
        params.y = y - diameterPx / 2;

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            params.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }

        try {
            Log.d("ClickFeedback", "addView at (" + params.x + "," + params.y + "), raw=(" + x + "," + y + ")");
            wm.addView(dot, params);

            dot.postDelayed(() -> {
                try {
                    wm.removeView(dot);
                } catch (Exception ignore) {}
            }, visibleDurationMs);

        } catch (Exception e) {
            Log.w("ClickFeedback", "添加点击反馈失败", e);
        }
    }

    /**
     * 在指定的矩形區域顯示一個可見的矩形框（邊框或半透明填充），用於調試或反饋
     * 框會在 visibleDurationMs 毫秒後自動消失
     * 优化：复用 Paint 对象，避免频繁 GC
     *
     * @param x                  矩形左上角 X 座標（螢幕絕對座標）
     * @param y                  矩形左上角 Y 座標（螢幕絕對座標）
     * @param width              矩形寬度（像素）
     * @param height             矩形高度（像素）
     * @param visibleDurationMs  顯示持續時間（毫秒），建議 800~2000
     * @param borderColor        邊框顏色，例如 0xFF00FF00（綠色不透明）
     * @param borderWidthDp      邊框粗細（dp），建議 2~4
     * @param fillColor          填充顏色（可設為 Color.TRANSPARENT 只要邊框）
     */
    public void showRectFeedback(int x, int y, int width, int height,
                                 long visibleDurationMs,
                                 int borderColor,
                                 float borderWidthDp,
                                 int fillColor) {

        if (!isConnected()) {
            Log.w(TAG, "AccessibilityService 未連接，無法顯示矩形反饋");
            return;
        }

        final WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        if (wm == null) return;

        // 密度轉換
        final float density = getResources().getDisplayMetrics().density;
        final int borderWidthPx = (int) (borderWidthDp * density + 0.5f);

        try {
            ensureRectFeedbackView(wm);
            if (rectFeedbackView == null || rectFeedbackParams == null) {
                return;
            }

            mainHandler.removeCallbacks(hideRectFeedbackRunnable);
            rectFeedbackView.updateStyle(fillColor, borderColor, borderWidthPx);
            rectFeedbackParams.width = Math.max(1, width);
            rectFeedbackParams.height = Math.max(1, height);
            rectFeedbackParams.x = x;
            rectFeedbackParams.y = y;
            rectFeedbackView.setVisibility(View.VISIBLE);

            Log.d(TAG, "顯示矩形反饋: (" + x + "," + y + ") " + width + "x" + height);
            wm.updateViewLayout(rectFeedbackView, rectFeedbackParams);
            mainHandler.postDelayed(hideRectFeedbackRunnable, visibleDurationMs);

        } catch (Exception e) {
            Log.w(TAG, "添加矩形反饋失敗", e);
        }
    }

    private int getWidth() {
        WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        if (wm != null) {
            android.util.DisplayMetrics metrics = new android.util.DisplayMetrics();
            wm.getDefaultDisplay().getRealMetrics(metrics);
            return metrics.widthPixels;
        }
        return 1080; // 兜底
    }

    private int getHeight() {
        WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        if (wm != null) {
            android.util.DisplayMetrics metrics = new android.util.DisplayMetrics();
            wm.getDefaultDisplay().getRealMetrics(metrics);
            return metrics.heightPixels;
        }
        return 2400; // 兜底
    }
    /** 手势点击 */
    public boolean click(int x, int y, Runnable onDone, Runnable onFail) {
        int rotation = getCurrentPhysicalRotation(this);
//        int realX = x;
//        int realY = y;

        // 根据旋转方向转换坐标 todo 之前以为 无障碍需要转换坐标 但是后来发现不需要
//        switch (rotation) {
//            case Surface.ROTATION_0:
//                // 竖屏：坐标不变
//                break;
//            case Surface.ROTATION_90:
//                // 顺时针90°（Home键在右）
//                realX = y;
//                realY = getWidth() - x;  // 注意：getWidth() 是当前屏幕宽（已随旋转变化）
//                break;
//            case Surface.ROTATION_180:
//                realX = getWidth() - x;
//                realY = getHeight() - y;
//                break;
//            case Surface.ROTATION_270:
//                // 顺时针270°（Home键在左）
//                realX = getHeight() - y;
//                realY = x;
//                break;
//        }
//        x = realX;
//        y = realY;

        Path p = new Path();
        p.moveTo(x, y);

        GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(p, 0, CLICK_GESTURE_DURATION_MS);

        GestureDescription gd = new GestureDescription.Builder()
                .addStroke(stroke)
                .build();

        boolean ok = dispatchGesture(gd, new GestureResultCallback() {
            @Override
            public void onCompleted(GestureDescription gestureDescription) {
                super.onCompleted(gestureDescription);
                if (onDone != null) onDone.run();
            }

            @Override
            public void onCancelled(GestureDescription gestureDescription) {
                super.onCancelled(gestureDescription);
                if (onFail != null) onFail.run();
            }
        }, null);

        if (!ok && onFail != null) onFail.run();
        return ok;
    }
}
