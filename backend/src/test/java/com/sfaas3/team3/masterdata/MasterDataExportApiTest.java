package com.sfaas3.team3.masterdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.sfaas3.team3.common.exception.GlobalExceptionHandler;
import com.sfaas3.team3.masterdata.controller.MasterDataExportController;
import com.sfaas3.team3.masterdata.service.MasterDataExportService;
import com.sfaas3.team3.support.ApiTestSupport.Client;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class MasterDataExportApiTest extends MasterDataApiTest {

    @Test
    void generationFailureUsesCommonJsonError() throws Exception {
        MasterDataExportService service = mock(MasterDataExportService.class);
        when(service.export()).thenThrow(new IllegalStateException("internal database detail"));
        var isolated = MockMvcBuilders.standaloneSetup(new MasterDataExportController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        var response = isolated.perform(get("/api/master-data/export")).andReturn().getResponse();
        assertError(response, 500, "INTERNAL_ERROR");
        assertThat(response.getContentType()).startsWith("application/json");
        assertThat(response.getHeader("Content-Disposition")).isNull();
        assertThat(response.getContentAsString()).doesNotContain("internal database detail");
    }

    @Test
    void anonymousExportIs401() throws Exception {
        assertError(new Client(mvc).perform(get("/api/master-data/export")).getResponse(),
                401, "UNAUTHENTICATED");
    }

    @Test
    void operatorExportIs403() throws Exception {
        assertError(loggedIn(OPERATOR_NO, "user1234").perform(get("/api/master-data/export")).getResponse(),
                403, "FORBIDDEN");
    }

    @Test
    void adminDownloadsWorkbook() throws Exception {
        Client admin = loggedIn(ADMIN_NO, "admin1234");
        MockHttpServletResponse response = admin.perform(get("/api/master-data/export")).getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentType()).isEqualTo(
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        assertThat(response.getHeader("Content-Disposition"))
                .isEqualTo("attachment; filename=\"ontrack-master-data.xlsx\"");
        assertThat(response.getContentAsByteArray()).startsWith((byte) 'P', (byte) 'K');
        Path output = Path.of("build/test-exports/master-data.xlsx");
        Files.createDirectories(output.getParent());
        Files.write(output, response.getContentAsByteArray());
        assertThat(admin.perform(get("/api/master-data/export")).getResponse().getContentAsByteArray())
                .isEqualTo(response.getContentAsByteArray());
    }
}
