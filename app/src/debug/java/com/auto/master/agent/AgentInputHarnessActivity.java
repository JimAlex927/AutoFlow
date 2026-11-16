package com.auto.master.agent;

import android.app.Activity;
import android.os.Bundle;
import android.text.InputType;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import com.auto.master.auto.AutoAccessibilityService;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/** Debug-only isolated editor fixture. No network, recipients, message sending or project writes. */
public final class AgentInputHarnessActivity extends Activity {
    public EditText editor;
    public int submissions;
    private final Handler main = new Handler(Looper.getMainLooper());
    private TextView status;
    private Thread selfTest;
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(32, 64, 32, 32);
        editor = new EditText(this); editor.setId(android.view.View.generateViewId());
        editor.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        editor.setHint("独立输入测试，不连接任何聊天服务");
        editor.setOnEditorActionListener((v, id, event) -> { submissions++; return true; });
        root.addView(editor, new LinearLayout.LayoutParams(-1, -2));
        Button button = new Button(this); button.setText("仅测试按钮，不发送任何数据");
        button.setOnClickListener(v -> submissions++); root.addView(button);
        status = new TextView(this); status.setText("独立测试：不会调用模型或任何聊天服务"); root.addView(status);
        Button run = new Button(this); run.setText("开始独立输入测试");
        run.setOnClickListener(v -> startSelfTest()); root.addView(run);
        setContentView(root);
        editor.requestFocus();
        editor.postDelayed(() -> ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                .showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT), 250);
        if (getIntent().getBooleanExtra("run_self_test", false)) startSelfTest();
    }

    private void startSelfTest() {
        if (selfTest != null && selfTest.isAlive()) return;
        status.setText("等待无障碍服务与本测试输入框连接…");
        selfTest = new Thread(() -> {
            try {
                long deadline = SystemClock.uptimeMillis() + 30000;
                AutoAccessibilityService service = null;
                AgentFocusedTextInput.State state = null;
                long previous = -1;
                int stable = 0;
                while (SystemClock.uptimeMillis() < deadline) {
                    if (Thread.currentThread().isInterrupted()) return;
                    service = AutoAccessibilityService.get();
                    if (service != null) {
                        AutoAccessibilityService active = service;
                        state = onMain(() -> AgentFocusedTextInput.inspect(active));
                        if (state.ready && getPackageName().equals(state.packageName)) {
                            stable = state.revision == previous ? stable + 1 : 0;
                            previous = state.revision;
                            if (stable >= 6) break;
                        } else stable = 0;
                    }
                    Thread.sleep(100);
                }
                if (service == null || state == null || !state.ready || !getPackageName().equals(state.packageName)) {
                    throw new IllegalStateException("service_or_editor_not_ready");
                }
                String synthetic = "autoflow-test-only 中文";
                AgentFocusedTextInput.Prepared prepared = AgentFocusedTextInput.prepare(state, getPackageName(), synthetic);
                AutoAccessibilityService active = service;
                onMain(() -> { AgentFocusedTextInput.commit(active, prepared); return null; });
                Thread.sleep(500);
                boolean correct = onMain(() -> synthetic.contentEquals(editor.getText()) && submissions == 0);
                if (!correct) throw new IllegalStateException("text_or_submit_check_failed");
                AgentFocusedTextInput.State nonEmpty = onMain(() -> AgentFocusedTextInput.inspect(active));
                boolean guarded = false;
                try { AgentFocusedTextInput.prepare(nonEmpty, getPackageName(), "must-not-append"); }
                catch (AgentEngine.HandoffRequired e) { guarded = "editor_not_empty".equals(e.reasonCode); }
                if (!guarded) throw new IllegalStateException("draft_guard_failed");
                android.util.Log.i("AgentInputSelfTest", "PASS focused_commit_once no_enter_or_send=true draft_guard=true");
                main.post(() -> status.setText("通过：已输入一次，未触发回车/发送，已有草稿保护生效"));
            } catch (Exception e) {
                if (e instanceof InterruptedException) { Thread.currentThread().interrupt(); return; }
                String reason = e instanceof AgentEngine.HandoffRequired
                        ? ((AgentEngine.HandoffRequired) e).reasonCode : e.getClass().getSimpleName();
                android.util.Log.w("AgentInputSelfTest", "NOT_PASSED reason=" + reason);
                main.post(() -> status.setText("尚未通过：" + reason + "。请确认无障碍已连接，然后重试独立测试。"));
            }
        }, "AgentInputSelfTest");
        selfTest.start();
    }

    private <T> T onMain(Callable<T> work) throws Exception {
        FutureTask<T> task = new FutureTask<>(() -> {
            if (isFinishing() || isDestroyed()) throw new IllegalStateException("test_closed");
            return work.call();
        });
        main.post(task);
        return task.get(3, TimeUnit.SECONDS);
    }

    @Override protected void onResume() {
        super.onResume();
        if (editor != null) editor.postDelayed(() -> {
            editor.requestFocus();
            ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT);
        }, 300);
    }

    @Override protected void onDestroy() {
        if (selfTest != null) selfTest.interrupt();
        super.onDestroy();
    }
}
