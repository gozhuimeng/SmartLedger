package com.javawork.SmartLedger.common;

public enum ErrorCode {

	BAD_REQUEST(400, "请求参数错误"),
	UNAUTHORIZED(401, "未登录或登录已过期"),
	FORBIDDEN(403, "无权执行该操作"),
	NOT_FOUND(404, "资源不存在"),
	CONFLICT(409, "数据冲突"),
	INTERNAL_ERROR(500, "服务器内部错误"),
	SERVICE_UNAVAILABLE(503, "服务暂时不可用");

	private final int code;

	private final String defaultMessage;

	ErrorCode(int code, String defaultMessage) {
		this.code = code;
		this.defaultMessage = defaultMessage;
	}

	public int getCode() {
		return this.code;
	}

	public String getDefaultMessage() {
		return this.defaultMessage;
	}

}
