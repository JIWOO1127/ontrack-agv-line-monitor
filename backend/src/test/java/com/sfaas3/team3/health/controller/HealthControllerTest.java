package com.sfaas3.team3.health.controller;

import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sfaas3.team3.health.repository.DbClock;
import com.sfaas3.team3.health.service.HealthService;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** Controller 단위 테스트. Controller는 HealthService만 받는다. DB 대신 가짜 DbClock을 Service에 넣는다. */
class HealthControllerTest {

    @Test
    void DB가_응답하면_200과_UP() throws Exception {
        DbClock fake = () -> OffsetDateTime.parse("2026-11-11T09:00:00+09:00");
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new HealthController(new HealthService(fake))).build();

        mvc.perform(get("/api/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.db").value("UP"))
                .andExpect(jsonPath("$.dbTime").exists());
    }

    @Test
    void DB가_실패하면_503과_DOWN() throws Exception {
        DbClock broken = () -> {
            throw new IllegalStateException("db down");
        };
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new HealthController(new HealthService(broken))).build();

        mvc.perform(get("/api/health"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.db").value("DOWN"))
                .andExpect(jsonPath("$.dbTime").value(nullValue()));
    }
}
