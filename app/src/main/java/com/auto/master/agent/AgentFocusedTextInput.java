package com.auto.master.agent;

import android.os.Build;
import android.view.inputmethod.EditorInfo;
import com.auto.master.auto.AutoAccessibilityService;

/** Android 13+ focused-editor input. No clipboard, shell, Enter key or automatic submission. */
public final class AgentFocusedTextInput {
    private AgentFocusedTextInput() {}

    public static final class State {
        public final boolean supported, ready;
        public final String packageName;
        public final int fieldId, inputType;
        public final long revision;
        private final Object connection;
        State(boolean supported, boolean ready, String pkg, int field, int type, long revision, Object connection) {
            this.supported = supported; this.ready = ready; this.packageName = pkg;
            this.fieldId = field; this.inputType = type; this.revision = revision; this.connection = connection;
        }
    }

    public static State inspect(AutoAccessibilityService service) {
        if (Build.VERSION.SDK_INT < 33) return new State(false, false, "", 0, 0, 0, null);
        return Api33.inspect(service);
    }

    public static final class Prepared {
        private final State expected;
        private final String packageName, text;
        private Prepared(State expected, String packageName, String text) {
            this.expected = expected; this.packageName = packageName; this.text = text;
        }
    }

    /** Runs on the execution worker: remote editor queries must never block the service's main thread. */
    public static Prepared prepare(State expected, String packageName, String text) throws AgentEngine.HandoffRequired {
        if (text == null || text.isEmpty() || text.length() > 4000) throw new AgentEngine.HandoffRequired(
                "invalid_input_text", "焦点输入需要 1~4000 字的文本，未提交");
        if (Build.VERSION.SDK_INT < 33 || expected == null || !expected.supported) {
            throw new AgentEngine.HandoffRequired("focused_input_unavailable", "当前设备未提供无障碍焦点输入通道（需 Android 13+）；请检查无障碍服务，不要反复返回重进");
        }
        if (!expected.ready || !packageName.equals(expected.packageName)) {
            throw new AgentEngine.HandoffRequired("focused_input_not_ready", "没有属于当前 App 的已聚焦输入框；请先点击当前页的输入区域，而不是返回列表");
        }
        if (!safeInputType(expected.inputType)) throw new AgentEngine.HandoffRequired("sensitive_editor", "密码或未知输入类型，不自动输入");
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            throw new AgentEngine.HandoffRequired("input_thread_error", "焦点输入检查必须在后台执行，未提交文本");
        }
        Api33.requireEmpty(expected);
        return new Prepared(expected, packageName, text);
    }

    public static void commit(AutoAccessibilityService service, Prepared prepared) throws AgentEngine.HandoffRequired {
        if (Build.VERSION.SDK_INT < 33 || prepared == null) throw new AgentEngine.HandoffRequired("focused_input_unavailable", "焦点输入通道不可用");
        Api33.commit(service, prepared.expected, prepared.packageName, prepared.text);
    }

    public static boolean safeInputType(int type) {
        int kind = type & 15, variation = type & 4080;
        if (kind == 1) return variation != 128 && variation != 144 && variation != 224;
        if (kind == 2) return variation != 16;
        return kind == 3 || kind == 4;
    }

    @androidx.annotation.RequiresApi(33)
    public static android.accessibilityservice.InputMethod createInputMethod(AutoAccessibilityService service) {
        return new android.accessibilityservice.InputMethod(service) {
            @Override public void onStartInput(EditorInfo info, boolean restarting) {
                super.onStartInput(info, restarting);
                service.advanceAgentInputRevision();
            }
            @Override public void onFinishInput() {
                service.advanceAgentInputRevision();
                super.onFinishInput();
            }
            @Override public void onUpdateSelection(int oldStart, int oldEnd, int newStart, int newEnd,
                                                     int candidatesStart, int candidatesEnd) {
                super.onUpdateSelection(oldStart, oldEnd, newStart, newEnd, candidatesStart, candidatesEnd);
                if (oldStart != newStart || oldEnd != newEnd) service.advanceAgentInputRevision();
            }
        };
    }

    @androidx.annotation.RequiresApi(33)
    private static final class Api33 {
        static State inspect(AutoAccessibilityService service) {
            android.accessibilityservice.InputMethod ime = service.getInputMethod();
            if (ime == null) return new State(false, false, "", 0, 0, service.getAgentInputRevision(), null);
            EditorInfo editor = ime.getCurrentInputEditorInfo();
            Object connection = ime.getCurrentInputConnection();
            return new State(true, editor != null && connection != null && ime.getCurrentInputStarted(),
                    editor == null || editor.packageName == null ? "" : editor.packageName,
                    editor == null ? 0 : editor.fieldId, editor == null ? 0 : editor.inputType,
                    service.getAgentInputRevision(), connection);
        }

        static void commit(AutoAccessibilityService service, State expected, String pkg, String text)
                throws AgentEngine.HandoffRequired {
            State current = inspect(service);
            if (!current.ready || !pkg.equals(current.packageName)) {
                throw new AgentEngine.HandoffRequired("focused_input_not_ready", "没有属于当前 App 的已聚焦输入框；请先在当前聊天页点击输入区域，而不是返回列表");
            }
            if (!safeInputType(current.inputType)) {
                throw new AgentEngine.HandoffRequired("sensitive_editor", "焦点输入框为密码或未知输入类型，不自动输入");
            }
            if (!expected.ready || current.revision != expected.revision || current.fieldId != expected.fieldId
                    || current.inputType != expected.inputType || !current.packageName.equals(expected.packageName)) {
                throw new AgentEngine.HandoffRequired("editor_changed", "输入焦点自观察后发生变化，未提交文本，请重新核对目标输入框");
            }
            android.accessibilityservice.InputMethod.AccessibilityInputConnection connection =
                    (android.accessibilityservice.InputMethod.AccessibilityInputConnection) current.connection;
            connection.commitText(text, 1, null);
        }

        static void requireEmpty(State expected) throws AgentEngine.HandoffRequired {
            android.accessibilityservice.InputMethod.AccessibilityInputConnection connection =
                    (android.accessibilityservice.InputMethod.AccessibilityInputConnection) expected.connection;
            android.view.inputmethod.SurroundingText around = connection.getSurroundingText(1, 1, 0);
            if (around == null || around.getText() == null || around.getText().length() != 0) {
                throw new AgentEngine.HandoffRequired("editor_not_empty", "输入框已有草稿或无法确认其为空；未覆盖、追加或重发，请人工核对");
            }
        }
    }
}
