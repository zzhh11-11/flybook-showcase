package com.flight.service;

/**
 * 短信发送失败时抛出的运行时异常。
 *
 * <p>用于在短信服务商 API 调用失败、网络异常或返回业务错误时
 * 中断流程并向上层传递错误信息。</p>
 */
public class SmsSendException extends RuntimeException {

    /**
     * 使用指定的错误信息构造异常。
     *
     * @param message 描述短信发送失败原因的错误信息
     */
    public SmsSendException(String message) {
        super(message);
    }

    /**
     * 使用指定的错误信息和原因构造异常。
     *
     * @param message 描述短信发送失败原因的错误信息
     * @param cause   导致失败的底层异常
     */
    public SmsSendException(String message, Throwable cause) {
        super(message, cause);
    }
}
