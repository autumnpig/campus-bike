package cn.campusbike.http;

public record ApiResponse<T>(int code, String message, String requestId, T data) {}
