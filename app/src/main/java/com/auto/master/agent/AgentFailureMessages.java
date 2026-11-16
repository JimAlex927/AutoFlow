package com.auto.master.agent;

/** UI-safe diagnostics. Never echo arbitrary provider bodies, URLs, input text or credentials. */
public final class AgentFailureMessages {
    private AgentFailureMessages() {}
    public static String connection(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof AgentEngine.AgentFailure) return cause.getMessage();
            if (cause instanceof java.net.SocketTimeoutException) return "连接测试超时，请检查网络和模型服务；可以重试或继续保存配置";
            if (cause instanceof java.net.UnknownHostException) return "无法解析模型服务域名，请检查 Base URL 和网络/DNS";
            if (cause instanceof javax.net.ssl.SSLException) return "HTTPS 证书或 TLS 连接失败，请检查服务证书和手机时间";
            if (cause instanceof java.net.ConnectException) return "无法连接模型服务，请检查端口、网络和服务状态";
            if (cause instanceof InterruptedException) return "连接测试已取消";
        }
        return "连接测试失败，请检查地址、网络及模型协议（" + failure.getClass().getSimpleName() + "）";
    }
    public static String storage(Throwable failure) {
        return "本机模型配置未保存（" + failure.getClass().getSimpleName()
                + "）。若为密钥库错误，请先解锁手机再重试；不会退回明文保存。";
    }
}
