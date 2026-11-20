package com.sfaas3.team3.localization.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.jayway.jsonpath.JsonPath;
import com.sfaas3.team3.support.ApiTestSupport;
import com.sfaas3.team3.support.ApiTestSupport.Client;
import com.sfaas3.team3.support.FakeUserRepositoryConfig;
import com.sfaas3.team3.user.domain.Role;
import com.sfaas3.team3.user.repository.InMemoryUserRepository;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.context.WebApplicationContext;

@SpringBootTest(properties = "ontrack.alert.ollama-url=")
@Import(FakeUserRepositoryConfig.class)
class UiTranslationApiTest {
    @Autowired WebApplicationContext context;
    @Autowired InMemoryUserRepository users;
    @Autowired PasswordEncoder passwordEncoder;

    @Test
    void authenticatedOperatorCanGetTranslationFallbackWithoutCsrf() throws Exception {
        var mvc = ApiTestSupport.mockMvc(context);
        assertThat(mvc.perform(get("/api/ui-translations/ja")).andReturn().getResponse().getStatus()).isEqualTo(401);

        users.seed("70000001", passwordEncoder.encode("user1234"), "관제요원", Role.OPERATOR, true);
        var client = new Client(mvc);
        client.login("70000001", "user1234");
        var response = client.perform(get("/api/ui-translations/ja")).getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        Map<String, Object> json = JsonPath.read(response.getContentAsString(), "$");
        assertThat(json).containsEntry("language", "ja").containsEntry("source", "fallback")
                .containsEntry("messages", Map.of());
        assertThat(client.perform(get("/api/ui-translations/xx")).getResponse().getStatus()).isEqualTo(400);
    }
}
