package com.sfaas3.team3.common.exception;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;

@ExtendWith(OutputCaptureExtension.class)
class GlobalExceptionHandlerTest {

    @RestController
    static class DisconnectingController {
        @GetMapping(path = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
        String stream() throws AsyncRequestNotUsableException {
            // SSE 탭을 닫거나 연결이 끊기면 컨테이너가 알려 주는 예외
            throw new AsyncRequestNotUsableException("disconnected client", new IOException("Broken pipe"));
        }
    }

    final MockMvc mvc = MockMvcBuilders.standaloneSetup(new DisconnectingController())
            .setControllerAdvice(new GlobalExceptionHandler()).build();

    @Test
    void 클라이언트가_끊긴_SSE_요청은_오류_본문을_쓰지_않고_오류_로그도_남기지_않는다(CapturedOutput output) throws Exception {
        MvcResult result = mvc.perform(get("/stream").accept(MediaType.TEXT_EVENT_STREAM)).andReturn();

        assertThat(result.getResolvedException()).isInstanceOf(AsyncRequestNotUsableException.class);
        assertThat(result.getResponse().getContentAsString()).isEmpty();
        // 탭을 닫을 때마다 "처리하지 못한 오류"(ERROR)나 오류 본문 변환 실패(WARN)가 남으면 안 된다.
        assertThat(output.getAll()).doesNotContain("처리하지 못한 오류").doesNotContain("HttpMessageNotWritableException");
    }
}
