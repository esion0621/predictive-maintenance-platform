package com.predict.config;

import com.predict.dto.ApiResponse;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.http.server.ServletServerHttpResponse;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** HTTP 状态码应与 ApiResponse.code 一致（400/404/500），成功时保持 200。 */
class ApiResponseStatusAdviceTest {

    private final ApiResponseStatusAdvice advice = new ApiResponseStatusAdvice();

    private int statusAfterWriting(Object body) {
        MockHttpServletResponse servletResponse = new MockHttpServletResponse();
        ServletServerHttpResponse response = new ServletServerHttpResponse(servletResponse);
        advice.beforeBodyWrite(body, null, null, null, null, response);
        return servletResponse.getStatus();
    }

    @Test
    void successStays200() {
        assertEquals(HttpStatus.OK.value(), statusAfterWriting(ApiResponse.success(List.of())));
    }

    @Test
    void notFoundMapsTo404() {
        assertEquals(HttpStatus.NOT_FOUND.value(), statusAfterWriting(ApiResponse.error(404, "未找到当前激活的模型版本")));
    }

    @Test
    void badRequestMapsTo400() {
        assertEquals(HttpStatus.BAD_REQUEST.value(), statusAfterWriting(ApiResponse.error(400, "设备ID不能为空")));
    }

    @Test
    void serverErrorMapsTo500() {
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR.value(), statusAfterWriting(ApiResponse.error("获取数据失败")));
    }
}
