package com.auto.master.Task.Operation;

/**
 * All supported operation types in AutoMaster.
 * Replaces legacy magic integer constants with a typed enum.
 */
public enum OperationType {

    CLICK(1, "点击", "click"),
    DELAY(2, "延时", "delay"),
    CROP_REGION(3, "截图区域", "crop"),
    LOAD_IMG_TO_MAT(4, "加载资源", "load"),
    GESTURE(5, "手势", "gesture"),
    MATCH_TEMPLATE(6, "模板匹配", "match"),
    MATCH_MAP_TEMPLATE(7, "图集匹配", "matchmap"),
    JUMP_TASK(8, "跳转任务", "jump"),
    VARIABLE_SCRIPT(11, "JS脚本", "script"),
    VARIABLE_MATH(12, "数学运算", "math"),
    VARIABLE_TEMPLATE(13, "模板变量", "template"),
    APP_LAUNCH(14, "启动应用", "app"),
    SWITCH_BRANCH(15, "多路分支", "switch"),
    LOOP(16, "二分路", "loop"),
    BACK_KEY(17, "返回按键", "back"),
    COLOR_MATCH(18, "颜色匹配", "color"),
    COLOR_SEARCH(19, "区域找色", "color_search"),
    HTTP_REQUEST(20, "HTTP请求", "http_request"),
    DYNAMIC_DELAY(21, "动态延时", "dynamic_delay"),
    SET_CAPTURE_SCALE(22, "采集倍率", "set_scale"),
    APP_CLOSE(23, "关闭应用", "app_close"),
    ACCESSIBILITY_NODE(24, "无障碍节点", "a11y_node"),
    MTRY(25, "多次尝试节点", "mtry"),
    OCR_TEXT(26, "OCR识别", "ocr"),
    AI_DETECT(27, "AI目标检测", "ai_detect"),
    PLAY_AUDIO(28, "播放音频", "play_audio"),
    SET_SYSTEM_PARAM(29, "修改系统参数", "set_sys_param"),
    LOG_OUTPUT(30, "日志输出", "log_output"),
    SET_SCREEN_BRIGHTNESS(31, "修改屏幕亮度", "set_brightness"),
    REPEAT_EXECUTION(32, "循环执行", "repeat_execution"),
    AGENT(33, "Agent 智能操作", "agent");

    private final int code;
    private final String displayName;
    private final String iconKey;
    private static final java.util.Map<Integer, OperationType> LOOKUP = new java.util.HashMap<>();

    static {
        for (OperationType type : values()) {
            LOOKUP.put(type.code, type);
        }
    }

    OperationType(int code, String displayName, String iconKey) {
        this.code = code;
        this.displayName = displayName;
        this.iconKey = iconKey;
    }

    public int getCode() {
        return code;
    }

    public String getDisplayName() {
        return displayName;
    }

    public String getIconKey() {
        return iconKey;
    }

    public static OperationType fromCode(int code) {
        return LOOKUP.get(code);
    }

    public static OperationType fromCode(Integer code) {
        return code == null ? null : fromCode(code.intValue());
    }
}
