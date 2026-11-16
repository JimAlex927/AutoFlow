package com.auto.master.floatwin;

import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.widget.*;
import com.auto.master.R;
import com.auto.master.Task.Operation.MetaOperation;
import com.auto.master.agent.*;
import org.json.JSONObject;

/** First-version configuration UI. Credentials stay in the device-local profile store. */
final class AgentNodeDialog {
    interface Save { boolean save(JSONObject input, String name) throws Exception; }
    private final FloatWindowHost host;
    private final DialogHelpers helpers;
    private final AgentProfileStore store;
    private final Handler main = new Handler(Looper.getMainLooper());
    private TextView statusView;
    private ScrollView formScroll;
    private AgentModelClient testingClient;
    private Thread testingThread;
    private int testGeneration;
    private Runnable testTimeout;
    private final java.util.concurrent.ExecutorService storageWorker = java.util.concurrent.Executors.newSingleThreadExecutor();

    AgentNodeDialog(FloatWindowHost host, DialogHelpers helpers) {
        this.host = host;
        this.helpers = helpers;
        this.store = new AgentProfileStore(host.getContext());
    }

    void show(JSONObject existing, Save save, OperationDialogFactory.OperationPickerLauncher picker) {
        LinearLayout root = new LinearLayout(host.getContext());
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(host.dp(14), host.dp(12), host.dp(14), host.dp(12));
        root.setBackgroundResource(R.drawable.dialog_background);
        LinearLayout header = new LinearLayout(host.getContext());
        header.setId(R.id.dialog_drag_header);
        header.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextView title = label("Agent 智能操作 · 预览版");
        title.setTextSize(17);
        header.addView(title, new LinearLayout.LayoutParams(0, host.dp(44), 1));
        TextView close = button("关闭");
        header.addView(close);
        close.setOnClickListener(v -> helpers.safeRemoveView(root));
        root.addView(header);
        ScrollView scroll = new ScrollView(host.getContext());
        formScroll = scroll;
        LinearLayout form = new LinearLayout(host.getContext());
        form.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(form);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        form.addView(label("手机端自研引擎：观察 → 决策 → 执行 → 结果反馈。优先原生工具调用，兼容 JSON 服务。默认逐步确认，可为此节点开启 Full Access。"));
        JSONObject input = existing == null ? new JSONObject() : existing.optJSONObject("inputMap");
        if (input == null) input = new JSONObject();
        LinearLayout recoveryForm = new LinearLayout(host.getContext());
        recoveryForm.setOrientation(LinearLayout.VERTICAL);
        recoveryForm.setTag("agent_recovery_section");
        recoveryForm.setVisibility(existing == null ? View.GONE : View.VISIBLE);
        form.addView(recoveryForm, 0);
        TextView recoveryTitle = label("续跑恢复（不受持续任务开关影响）");
        recoveryTitle.setTextSize(15);
        recoveryForm.addView(recoveryTitle);
        TextView recoveryStatus = label("正在读取本机续跑记录…");
        recoveryStatus.setTag("agent_recovery_status");
        recoveryForm.addView(recoveryStatus);
        Runnable refreshRecovery = () -> {
            if (existing == null) return;
            storageWorker.execute(() -> {
                String message;
                boolean review = false;
                try {
                    AgentContinuousState state = new AgentContinuousStore(host.getContext()).inspect(existing.optString("id"));
                    message = state.pendingAction ? "上次动作有待观察记录（tool=" + state.pendingTool
                            + "），不会拦截启动。直接运行即可重新观察并继续，无需人工确认或清除记录。"
                            : "没有待核实动作；已保存轮数：" + state.rounds + "。可直接运行，或清除记录重新开始。";
                } catch (Exception e) { message = "无法读取续跑记录，请检查本机存储后重试；未清除任何记录。"; review = true; }
                String summary = message;
                boolean needsReview = review;
                main.post(() -> {
                    if (!root.isAttachedToWindow()) return;
                    recoveryStatus.setText(summary);
                    recoveryStatus.setTextColor(needsReview ? 0xFFB3261E : 0xFF415064);
                });
            });
        };
        EditText name = field(form, "节点名称", existing == null ? "Agent 智能操作" : existing.optString("name"));
        name.setTag("agent_name");
        EditText prompt = field(form, "任务提示词（支持 ${变量}；请写明目标、要求和结束条件）",
                input.optString("AGENT_PROMPT", ""));
        prompt.setSingleLine(false);
        prompt.setTag("agent_prompt");
        prompt.setMinLines(3);
        LinearLayout modelForm = new LinearLayout(host.getContext());
        modelForm.setOrientation(LinearLayout.VERTICAL);
        modelForm.setTag("agent_model_section");
        TextView modelToggle = button("模型连接设置 ▾");
        modelToggle.setTag("agent_model_toggle");
        form.addView(modelToggle);
        form.addView(modelForm);
        modelToggle.setOnClickListener(v -> {
            boolean expand = modelForm.getVisibility() != View.VISIBLE;
            modelForm.setVisibility(expand ? View.VISIBLE : View.GONE);
            modelToggle.setText(expand ? "模型连接设置 ▾" : "模型连接设置 ▸");
        });
        modelForm.addView(label("本机模型配置（不随项目导出；同名配置修改会影响所有引用节点）"));
        AutoCompleteTextView profileName = new AutoCompleteTextView(host.getContext());
        profileName.setSingleLine(true);
        profileName.setTag("agent_profile");
        profileName.setTextColor(0xFF243244);
        profileName.setText(input.optString("AGENT_PROFILE", "默认模型"));
        profileName.setThreshold(0);
        profileName.setAdapter(new ArrayAdapter<>(host.getContext(), android.R.layout.simple_dropdown_item_1line, store.names()));
        modelForm.addView(profileName);
        EditText url = field(modelForm, "Base URL（HTTP / HTTPS，通常以 /v1 结尾）", "");
        url.setTag("agent_url");
        url.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        TextView httpWarning = label("注意：HTTP 不加密，API Key、任务和截图可能被窃听或篡改。仅建议在可信网络中使用。公网请使用 HTTPS。");
        httpWarning.setTag("agent_http_warning");
        httpWarning.setTextColor(0xFFB3261E);
        httpWarning.setVisibility(View.GONE);
        modelForm.addView(httpWarning);
        url.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                httpWarning.setVisibility(s.toString().trim().toLowerCase(java.util.Locale.ROOT)
                        .startsWith("http://") ? View.VISIBLE : View.GONE);
            }
            @Override public void afterTextChanged(android.text.Editable s) {}
        });
        EditText model = field(modelForm, "Model Name（需支持图片理解或控件推理及工具调用 / JSON）", "");
        model.setTag("agent_model");
        EditText apiKey = field(modelForm, "API Key（仅保存在本机加密配置中）", "");
        apiKey.setTag("agent_api_key");
        apiKey.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        apiKey.setTransformationMethod(android.text.method.PasswordTransformationMethod.getInstance());
        apiKey.setLongClickable(true);
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            apiKey.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
            apiKey.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                    | android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        }
        LinearLayout keyActions = new LinearLayout(host.getContext());
        keyActions.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextView pasteKey = button("粘贴 API Key");
        pasteKey.setTag("agent_paste_key");
        keyActions.addView(pasteKey, new LinearLayout.LayoutParams(0, host.dp(48), 1));
        CheckBox showKey = new CheckBox(host.getContext());
        showKey.setTag("agent_show_key");
        showKey.setText("显示明文");
        showKey.setTextColor(0xFF415064);
        keyActions.addView(showKey, new LinearLayout.LayoutParams(-2, host.dp(48)));
        modelForm.addView(keyActions);
        showKey.setOnCheckedChangeListener((button, checked) -> {
            int start = apiKey.getSelectionStart(), end = apiKey.getSelectionEnd();
            apiKey.setTransformationMethod(checked ? null : android.text.method.PasswordTransformationMethod.getInstance());
            if (start >= 0 && end >= 0) apiKey.setSelection(Math.min(start, apiKey.length()), Math.min(end, apiKey.length()));
        });
        pasteKey.setOnClickListener(v -> {
            apiKey.requestFocus();
            try {
                android.content.ClipboardManager clipboard = (android.content.ClipboardManager)
                        host.getContext().getSystemService(android.content.Context.CLIPBOARD_SERVICE);
                android.content.ClipData clip = clipboard == null ? null : clipboard.getPrimaryClip();
                CharSequence text = clip == null || clip.getItemCount() == 0 ? null : clip.getItemAt(0).getText();
                if (text == null || text.toString().trim().isEmpty()) {
                    showStatus("无法读取可粘贴文本。请先复制 Key；若系统限制剪贴板，请长按输入框使用系统粘贴。", true);
                    return;
                }
                apiKey.setText(text.toString().trim());
                apiKey.setSelection(apiKey.length());
                showStatus("API Key 已粘贴；可勾选显示明文核对，不会把 Key 写入日志", false);
            } catch (SecurityException e) {
                showStatus("系统限制了剪贴板读取，请长按 API Key 输入框使用系统粘贴", true);
            }
        });
        Runnable loadProfile = () -> {
            showKey.setChecked(false);
            try {
                AgentProfileStore.Profile profile = store.load(profileName.getText().toString().trim());
                url.setText(profile.baseUrl);
                model.setText(profile.model);
                apiKey.setText(profile.apiKey);
            } catch (Exception ignored) { url.setText(""); model.setText(""); apiKey.setText(""); }
        };
        loadProfile.run();
        if (!url.getText().toString().isEmpty() && !model.getText().toString().isEmpty()) {
            modelForm.setVisibility(View.GONE);
            modelToggle.setText("模型连接设置 ▸");
        }
        profileName.setOnItemClickListener((p, v, position, id) -> loadProfile.run());
        TextView saveProfile = button("保存本机模型配置");
        modelForm.addView(saveProfile);
        saveProfile.setOnClickListener(v -> {
            if (!validateProfile(profileName, url, model)) return;
            AgentProfileStore.Profile profile = readProfile(profileName, url, model, apiKey);
            saveProfile.setEnabled(false);
            showStatus("正在加密保存本机模型配置…", false);
            storageWorker.execute(() -> {
                try {
                    store.save(profile);
                    main.post(() -> {
                        if (!root.isAttachedToWindow()) return;
                        saveProfile.setEnabled(true);
                        profileName.setAdapter(new ArrayAdapter<>(host.getContext(), android.R.layout.simple_dropdown_item_1line, store.names()));
                        showStatus("模型配置已加密保存在本机", false);
                    });
                } catch (Exception e) {
                    main.post(() -> {
                        if (!root.isAttachedToWindow()) return;
                        saveProfile.setEnabled(true);
                        showStatus(AgentFailureMessages.storage(e), true);
                    });
                }
            });
        });
        TextView test = button("测试模型连接 / 动作协议（不上传屏幕）");
        test.setTag("agent_test");
        modelForm.addView(test);
        test.setOnClickListener(v -> {
            if (testingClient != null) {
                cancelConnectionTest();
                test.setText("测试模型连接 / 动作协议（不上传屏幕）");
                showStatus("连接测试已取消，可以修改配置后重试", false);
                return;
            }
            if (!validateProfile(profileName, url, model)) return;
            AgentProfileStore.Profile profile = readProfile(profileName, url, model, apiKey);
            int generation = ++testGeneration;
            AgentModelClient client = new AgentModelClient(profile, () -> 0L);
            testingClient = client;
            test.setText("正在测试连接…点击取消");
            showStatus("正在连接模型服务（最长 45 秒，不上传屏幕）。测试未通过也可以保存配置。", false);
            testTimeout = () -> {
                if (testGeneration != generation) return;
                cancelConnectionTest();
                test.setText("重新测试连接");
                showStatus("测试超过 45 秒已取消，请检查网络或服务；可以继续保存配置", true);
            };
            main.postDelayed(testTimeout, 45000);
            testingThread = new Thread(() -> {
                String message;
                boolean failed = false;
                try (AgentModelClient ignored = client) {
                    AgentEngine.Action action = client.decide("Connection test only. Do not operate a device. Return finish with summary OK.",
                            new AgentEngine.Observation("test", "test", "{\"observation_id\":\"test\"}", null), java.util.Collections.emptyList());
                    action.validate("test");
                    message = "finish".equals(action.tool) ? "连接通过 · " + client.protocolLabel()
                            + "（未验证手机任务成功率）" : "连接成功，但模型未按测试协议返回 finish";
                } catch (Exception e) { message = AgentFailureMessages.connection(e); failed = true; }
                String outcome = message;
                boolean error = failed;
                main.post(() -> {
                    if (testGeneration != generation || !root.isAttachedToWindow()) return;
                    main.removeCallbacks(testTimeout);
                    testingClient = null;
                    testingThread = null;
                    test.setText("重新测试连接");
                    showStatus(outcome, error);
                });
            }, "AgentConnectionTest");
            testingThread.start();
        });
        EditText packages = field(form, "允许操作的 App 包名（普通模式必填；Full Access 下忽略，可留空）", input.optString("AGENT_PACKAGES", ""));
        packages.setTag("agent_packages");
        CheckBox consent = new CheckBox(host.getContext());
        consent.setTag("agent_consent");
        consent.setText("允许将目标 App 的控件文字发送到此模型服务");
        consent.setChecked(input.optBoolean("AGENT_CONSENT", false));
        consent.setTextColor(0xFF415064);
        form.addView(consent);
        CheckBox vision = new CheckBox(host.getContext());
        vision.setText("同时上传屏幕截图（需录屏权限；截图可能包含通知/悬浮窗等隐私）");
        vision.setChecked(input.optBoolean("AGENT_VISION", false));
        vision.setTextColor(0xFF415064);
        form.addView(vision);
        CheckBox fullAccess = new CheckBox(host.getContext());
        fullAccess.setTag("agent_full_access");
        fullAccess.setText("Full Access：不限 App，自动执行，不再逐步弹出确认框");
        fullAccess.setTextColor(0xFFB3261E);
        boolean localFullAccess = false;
        if (existing != null && input.optBoolean("AGENT_FULL_ACCESS", false)) {
            try {
                localFullAccess = store.isFullAccessAuthorized(existing.optString("id"),
                        input.optString("AGENT_PROMPT"), input.optString("AGENT_PACKAGES"),
                        input.optString("AGENT_PROFILE"), input.optBoolean("AGENT_VISION"));
            } catch (Exception ignored) {}
        }
        fullAccess.setChecked(localFullAccess);
        form.addView(fullAccess);
        form.addView(label("风险：开启后所有工具均忽略 App 允许列表，可跨 App 观察、上传控件/截图、点击、输入、滑动、返回和启动 App，无需逐步确认。误操作可能产生实际影响，仅对可信任务开启，可随时暂停/停止。不读取本应用控制界面的控件树；截图仍可能包含悬浮窗，不能保证脱敏。不是 Root，不会自动授予无障碍、录屏等 Android 权限。导入项目不继承本机授权。"));
        CheckBox continuous = new CheckBox(host.getContext());
        continuous.setTag("agent_continuous");
        continuous.setText("持续任务模式：每轮完成后等待新变化，不直接结束");
        continuous.setTextColor(0xFF415064);
        continuous.setChecked(input.optBoolean("AGENT_CONTINUOUS", false));
        form.addView(continuous);
        LinearLayout continuousForm = new LinearLayout(host.getContext());
        continuousForm.setOrientation(LinearLayout.VERTICAL);
        form.addView(continuousForm);
        continuousForm.addView(label("适合持续观察、群聊等任务。请指定目标会话、回复规则和结束条件。无新变化时本地等待；连续空闲轮次将模型请求间隔从 15 秒逐步延长到 60 秒，执行操作后恢复。动画仍可能唤醒模型。达到预算会停止并保留记忆，暂停计入总时限。"));
        CheckBox generatedReplies = new CheckBox(host.getContext());
        generatedReplies.setTag("agent_generated_replies");
        generatedReplies.setText("授权按提示词在指定会话中自主生成回复（仅 Full Access；可能产生真实发送和模型费用）");
        generatedReplies.setTextColor(0xFFB3261E);
        boolean localContinuous = false;
        if (existing != null) {
            try {
                java.util.Map<String, Object> definition = new com.google.gson.Gson().fromJson(input.toString(),
                        new com.google.gson.reflect.TypeToken<java.util.Map<String, Object>>() {}.getType());
                localContinuous = store.isContinuousAuthorized(existing.optString("id"), AgentContinuousStore.definition(definition));
            } catch (Exception ignored) {}
        }
        generatedReplies.setChecked(localContinuous && input.optBoolean("AGENT_GENERATED_REPLIES", false));
        continuousForm.addView(generatedReplies);
        CheckBox resume = new CheckBox(host.getContext());
        resume.setTag("agent_resume");
        resume.setText("再次运行时继续本机检查点（不自动后台重启）");
        resume.setTextColor(0xFF415064);
        resume.setChecked(input.optBoolean("AGENT_RESUME", true));
        continuousForm.addView(resume);
        EditText poll = field(continuousForm, "无变化时本地检查间隔 / 秒（1~60，默认 5）", String.valueOf(input.optInt("AGENT_POLL_SECONDS", 5)));
        poll.setTag("agent_poll_seconds");
        poll.setInputType(InputType.TYPE_CLASS_NUMBER);
        TextView acknowledge = button("标记上次结果已核实（可选，不影响运行）");
        acknowledge.setTag("agent_acknowledge_checkpoint");
        recoveryForm.addView(acknowledge);
        acknowledge.setEnabled(existing != null);
        boolean[] acknowledgeConfirmed = {false};
        acknowledge.setOnClickListener(v -> {
            if (!acknowledgeConfirmed[0]) {
                acknowledgeConfirmed[0] = true;
                acknowledge.setText("确认：已核实聊天对象、草稿及发送结果");
                showStatus("此标记是可选记录，不是运行前置条件。若已核实上次结果，请先停止脚本，再次点击确认；也可不标记直接运行。", false);
                return;
            }
            acknowledge.setEnabled(false);
            storageWorker.execute(() -> {
                boolean success = false;
                if (!com.auto.master.auto.ScriptRunner.isAnyScriptRunning()) {
                    try { new AgentContinuousStore(host.getContext()).acknowledge(existing.optString("id")); success = true; }
                    catch (Exception ignored) {}
                }
                boolean saved = success;
                main.post(() -> {
                    if (!root.isAttachedToWindow()) return;
                    acknowledge.setEnabled(true);
                    acknowledgeConfirmed[0] = false;
                    acknowledge.setText("标记上次结果已核实（可选，不影响运行）");
                    showStatus(saved ? "人工核实已记录；记忆保留，可以重新运行节点继续。不会重放旧动作。"
                            : "未记录确认：请先停止所有脚本；若仍失败请检查本机存储后重试", !saved);
                    if (saved) refreshRecovery.run();
                });
            });
        });
        TextView clearMemory = button("清除本机续跑记录（重新开始）");
        clearMemory.setTag("agent_clear_checkpoint");
        recoveryForm.addView(clearMemory);
        clearMemory.setEnabled(existing != null);
        boolean[] clearConfirmed = {false};
        clearMemory.setOnClickListener(v -> {
            if (!clearConfirmed[0]) {
                clearConfirmed[0] = true;
                clearMemory.setText("确认清除（请先核实上次发送结果）");
                showStatus("此操作会遗忘已处理消息，可能再次回复。请先停止脚本，人工核实上次动作/发送结果；确认后再次点击清除。", true);
                return;
            }
            clearMemory.setEnabled(false);
            storageWorker.execute(() -> {
                if (com.auto.master.auto.ScriptRunner.isAnyScriptRunning()) {
                    main.post(() -> {
                        if (!root.isAttachedToWindow()) return;
                        clearMemory.setEnabled(true);
                        showStatus("请先停止正在运行的脚本，再清除续跑记录", true);
                    });
                    return;
                }
                boolean cleared;
                try { new AgentContinuousStore(host.getContext()).clear(existing.optString("id")); cleared = true; }
                catch (Exception e) { cleared = false; }
                boolean success = cleared;
                main.post(() -> {
                    if (!root.isAttachedToWindow()) return;
                    clearMemory.setEnabled(true);
                    clearConfirmed[0] = false;
                    clearMemory.setText("清除本机续跑记录（重新开始）");
                    showStatus(success ? "续跑记录已清除，下次从新任务开始；不会撤销已经执行的操作" : "清除续跑记录失败，请重试", !success);
                    if (success) refreshRecovery.run();
                });
            });
        });
        EditText steps = field(form, "最大模型规划次数（普通 1~100；持续 1~10000，含重试）", String.valueOf(input.optInt("AGENT_MAX_STEPS", continuous.isChecked() ? 300 : 30)));
        steps.setTag("agent_max_steps");
        steps.setInputType(InputType.TYPE_CLASS_NUMBER);
        EditText timeout = field(form, "总时限 / 秒（普通最多 1800；持续最多 86400，包括暂停和审批）", String.valueOf(input.optInt("AGENT_TIMEOUT_SECONDS", continuous.isChecked() ? 3600 : 300)));
        timeout.setTag("agent_timeout_seconds");
        timeout.setInputType(InputType.TYPE_CLASS_NUMBER);
        continuousForm.setVisibility(continuous.isChecked() ? View.VISIBLE : View.GONE);
        continuous.setOnCheckedChangeListener((v, checked) -> {
            continuousForm.setVisibility(checked ? View.VISIBLE : View.GONE);
            if (checked && "30".equals(steps.getText().toString())) steps.setText("300");
            if (checked && "300".equals(timeout.getText().toString())) timeout.setText("3600");
            if (!checked) {
                generatedReplies.setChecked(false);
                try { if (Integer.parseInt(steps.getText().toString()) > 100) steps.setText("30"); } catch (Exception ignored) {}
                try { if (Integer.parseInt(timeout.getText().toString()) > 1800) timeout.setText("300"); } catch (Exception ignored) {}
            }
        });
        EditText output = field(form, "结果变量名", input.optString("AGENT_RESULT_VAR", "agent_result"));
        EditText next = field(form, "成功后节点 ID（不填则结束）", input.optString(MetaOperation.NEXT_OPERATION_ID, ""));
        TextView pickNext = button("选择成功后节点");
        form.addView(pickNext);
        pickNext.setOnClickListener(v -> { if (picker != null) picker.showOperationPickerDialog("选择成功后节点", null, next::setText); });
        EditText fallback = field(form, "失败 / 接管后节点 ID（不填则结束）", input.optString(MetaOperation.FALLBACKOPERATIONID, ""));
        TextView pickFallback = button("选择失败后节点");
        form.addView(pickFallback);
        pickFallback.setOnClickListener(v -> { if (picker != null) picker.showOperationPickerDialog("选择失败后节点", null, fallback::setText); });
        form.addView(label("安全边界：只开放受限工具，不运行 Shell/代码；完成状态来自模型报告，不代表独立验证。Full Access 可按任务中明确的对象和内容发送普通消息；持续模式另行授权后可在指定会话中生成回复，必须先核对对象。发送结果不确定时接管，不重复发送。密码、验证码、付款、删除、系统授权仍需人工处理。"));
        statusView = label("配置保存在本机；连接测试与节点保存互不依赖");
        statusView.setTag("agent_status");
        statusView.setMaxLines(5);
        statusView.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        root.addView(statusView, new LinearLayout.LayoutParams(-1, -2));
        refreshRecovery.run();
        TextView confirm = button(existing == null ? "添加 Agent 节点" : "保存 Agent 节点");
        confirm.setTag("agent_confirm");
        root.addView(confirm, new LinearLayout.LayoutParams(-1, host.dp(48)));
        JSONObject originalInput = input;
        confirm.setOnClickListener(v -> {
            try {
                if (name.getText().toString().trim().isEmpty()) { fieldError(name, "请填写节点名称"); return; }
                if (!validateProfile(profileName, url, model)) return;
                if (prompt.getText().toString().trim().isEmpty()) { fieldError(prompt, "请填写任务提示词"); return; }
                if (!fullAccess.isChecked() && packages.getText().toString().trim().isEmpty()) {
                    fieldError(packages, "普通模式请填写允许的 App 包名，例如 com.android.settings"); return;
                }
                if (!consent.isChecked()) {
                    showStatus("尚未保存：请勾选允许上传控件信息的授权", true);
                    scroll.post(() -> scroll.smoothScrollTo(0, consent.getTop()));
                    return;
                }
                if (continuous.isChecked() && generatedReplies.isChecked() && !fullAccess.isChecked()) {
                    showStatus("自主生成并发送回复需要明确开启 Full Access；否则请取消自主回复授权", true); return;
                }
                Integer pollSeconds = continuous.isChecked() ? validateNumber(poll, 1, 60, "本地检查间隔") : 5;
                if (pollSeconds == null) return;
                Integer stepCount = validateNumber(steps, 1, continuous.isChecked() ? 10000 : 100, "最大规划次数");
                if (stepCount == null) return;
                Integer seconds = validateNumber(timeout, 15, continuous.isChecked() ? 86400 : 1800, "总时限（秒）");
                if (seconds == null) return;
                AgentProfileStore.Profile current = readProfile(profileName, url, model, apiKey);
                JSONObject updated = new JSONObject(originalInput.toString());
                updated.put("AGENT_PROFILE", current.name);
                updated.put("AGENT_PROMPT", prompt.getText().toString());
                updated.put("AGENT_PACKAGES", packages.getText().toString().trim());
                updated.put("AGENT_CONSENT", true);
                updated.put("AGENT_VISION", vision.isChecked());
                updated.put("AGENT_FULL_ACCESS", fullAccess.isChecked());
                updated.put("AGENT_CONTINUOUS", continuous.isChecked());
                updated.put("AGENT_GENERATED_REPLIES", continuous.isChecked() && generatedReplies.isChecked());
                updated.put("AGENT_RESUME", resume.isChecked());
                updated.put("AGENT_POLL_SECONDS", pollSeconds);
                updated.put("AGENT_MAX_STEPS", stepCount);
                updated.put("AGENT_TIMEOUT_SECONDS", seconds);
                updated.put("AGENT_RESULT_VAR", output.getText().toString().trim());
                updated.put(MetaOperation.NEXT_OPERATION_ID, next.getText().toString().trim());
                updated.put(MetaOperation.FALLBACKOPERATIONID, fallback.getText().toString().trim());
                showStatus("正在保存节点…", false);
                confirm.setEnabled(false);
                String nodeName = name.getText().toString().trim();
                storageWorker.execute(() -> {
                    try {
                        store.save(current);
                    } catch (Exception e) {
                        main.post(() -> {
                            if (!root.isAttachedToWindow()) return;
                            confirm.setEnabled(true);
                            showStatus(AgentFailureMessages.storage(e), true);
                        });
                        return;
                    }
                    main.post(() -> {
                        if (!root.isAttachedToWindow()) return;
                        try {
                            if (!save.save(updated, nodeName)) {
                                showStatus("节点未保存：写入当前 Task 失败，请检查 Task 是否仍存在或存储空间是否可用", true);
                            }
                        } catch (Exception e) {
                            showStatus("节点未保存（" + e.getClass().getSimpleName()
                                    + "），请检查当前 Task 和存储状态后重试；内容已保留", true);
                        } finally { confirm.setEnabled(true); }
                    });
                });
                // The factory callback closes only after CRUD reports success.
            } catch (Exception e) {
                showStatus("节点未保存（" + e.getClass().getSimpleName()
                        + "），请检查当前 Task 和存储状态后重试；已填写的内容仍然保留", true);
            }
        });
        WindowManager.LayoutParams layout = helpers.buildDialogLayoutParams(380, true);
        helpers.applyAdaptiveDialogViewport(layout, 380);
        // Fixed viewport for the scrollable form, including landscape.
        android.util.DisplayMetrics display = host.getContext().getResources().getDisplayMetrics();
        layout.height = Math.min(host.dp(620), (int) (display.heightPixels * 0.88f));
        layout.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE;
        root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {}
            @Override public void onViewDetachedFromWindow(View v) {
                cancelConnectionTest();
                storageWorker.shutdownNow();
            }
        });
        host.getWindowManager().addView(root, layout);
        helpers.setupDialogMoveAndScale(root, layout, 380, 620, null);
        view = root;
    }
    private View view;
    private void showStatus(String message, boolean error) {
        if (statusView == null) return;
        statusView.setTextColor(error ? 0xFFB3261E : 0xFF3167D8);
        statusView.setText(message);
    }
    private void fieldError(EditText field, String message) {
        // Validation must also reveal fields inside collapsed connection settings.
        android.view.ViewParent parent = field.getParent();
        while (parent instanceof View && parent != formScroll) {
            View ancestor = (View) parent;
            if ("agent_model_section".equals(ancestor.getTag())) {
                ancestor.setVisibility(View.VISIBLE);
                TextView toggle = formScroll.findViewWithTag("agent_model_toggle");
                if (toggle != null) toggle.setText("模型连接设置 ▾");
            }
            parent = parent.getParent();
        }
        field.setError(message);
        field.requestFocus();
        showStatus("尚未保存/测试：" + message, true);
        formScroll.post(() -> field.requestRectangleOnScreen(
                new android.graphics.Rect(0, 0, field.getWidth(), field.getHeight()), false));
    }
    private boolean validateProfile(EditText name, EditText url, EditText model) {
        if (name.getText().toString().trim().isEmpty() || name.getText().toString().trim().startsWith("consent:")
                || name.getText().toString().trim().startsWith("full_access:")) {
            fieldError(name, "请填写合法的模型配置名称（不能以 consent: 或 full_access: 开头）"); return false;
        }
        try { AgentProfileStore.endpoint(url.getText().toString()); }
        catch (IllegalArgumentException e) {
            fieldError(url, "Base URL 必须是 HTTP 或 HTTPS 地址，不能包含查询参数、片段或账号"); return false;
        }
        if (model.getText().toString().trim().isEmpty()) { fieldError(model, "请填写 Model Name"); return false; }
        return true;
    }
    private Integer validateNumber(EditText field, int min, int max, String title) {
        try {
            int value = Integer.parseInt(field.getText().toString().trim());
            if (value >= min && value <= max) return value;
        } catch (NumberFormatException ignored) {}
        fieldError(field, title + "必须是 " + min + "~" + max + " 的整数");
        return null;
    }
    private void cancelConnectionTest() {
        testGeneration++;
        if (testTimeout != null) main.removeCallbacks(testTimeout);
        AgentModelClient client = testingClient;
        testingClient = null;
        if (testingThread != null) testingThread.interrupt();
        testingThread = null;
        // HttpURLConnection.disconnect can wait for transport IO; never call it on the UI thread.
        if (client != null) new Thread(client::close, "CancelAgentConnectionTest").start();
    }
    void close() { if (view != null) helpers.safeRemoveView(view); }
    private AgentProfileStore.Profile readProfile(EditText name, EditText url, EditText model, EditText key) {
        AgentProfileStore.Profile profile = new AgentProfileStore.Profile();
        profile.name = name.getText().toString().trim();
        profile.baseUrl = url.getText().toString().trim();
        profile.model = model.getText().toString().trim();
        profile.apiKey = key.getText().toString().trim();
        return profile;
    }
    private TextView label(String text) {
        TextView label = new TextView(host.getContext());
        label.setText(text);
        label.setTextColor(0xFF415064);
        label.setTextSize(12);
        label.setPadding(0, host.dp(8), 0, host.dp(4));
        return label;
    }
    private EditText field(LinearLayout parent, String title, String value) {
        parent.addView(label(title));
        EditText field = new EditText(host.getContext());
        field.setSingleLine(true);
        field.setTextSize(14);
        field.setTextColor(0xFF243244);
        field.setText(value);
        parent.addView(field, new LinearLayout.LayoutParams(-1, -2));
        return field;
    }
    private TextView button(String text) {
        TextView button = label(text);
        button.setTextColor(0xFF3167D8);
        button.setGravity(android.view.Gravity.CENTER);
        button.setMinHeight(host.dp(48));
        button.setBackgroundResource(R.drawable.project_panel_toolbar_icon_bg);
        button.setClickable(true);
        button.setFocusable(true);
        return button;
    }
}
