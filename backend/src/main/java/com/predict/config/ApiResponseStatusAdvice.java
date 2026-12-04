package com.predict.config;

import com.predict.dto.ApiResponse;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

/**
 * 让 HTTP 状态码与 ApiResponse.code 一致（400/404/500），便于网关、监控和前端按状态码告警。
 */
@ControllerAdvice
public class ApiResponseStatusAdvice implements ResponseBodyAdvice<Object> {

    @Override
    public boolean supports(MethodParameter returnType, Class converterType) {
        return ApiResponse.class.isAssignableFrom(returnType.getParameterType());
    }

    @Override
    public Object beforeBodyWrite(Object body, MethodParameter returnType, MediaType selectedContentType,
                                  Class converterType, ServerHttpRequest request, ServerHttpResponse response) {
        if (body instanceof ApiResponse<?> && response instanceof ServletServerHttpResponse servletResponse) {
            Integer code = ((ApiResponse<?>) body).getCode();
            if (code != null && code != 200) {
                servletResponse.setStatusCode(org.springframework.http.HttpStatus.valueOf(code));
            }
        }
        return body;
    }
}
