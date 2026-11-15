package com.sfaas3.team3.health;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.OffsetDateTime;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class HealthControllerTest {

    @Test
    void DB가_응답하면_200과_UP() throws Exception {
        DbClock fake = () -> OffsetDateTime.parse("2026-11-11T09:00:00+09:00");
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new HealthController(fake)).build();

        mvc.perform(get("/api/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.db").value("UP"));
    }

    @Test
    void DB가_실패하면_503과_DOWN() throws Exception {
        DbClock broken = () -> {
            throw new IllegalStateException("db down");
        };
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new HealthController(broken)).build();

        mvc.perform(get("/api/health"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.db").value("DOWN"));
    }
}
