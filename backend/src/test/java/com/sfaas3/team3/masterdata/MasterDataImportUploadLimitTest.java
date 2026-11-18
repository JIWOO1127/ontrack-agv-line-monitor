package com.sfaas3.team3.masterdata;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.sfaas3.team3.support.FakeUserRepositoryConfig;
import com.sfaas3.team3.user.domain.Role;
import com.sfaas3.team3.user.repository.InMemoryUserRepository;
import java.io.ByteArrayOutputStream;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * 업로드 크기 제한을 실제 Tomcat으로 확인한다. MockMvc는 서블릿 컨테이너의 multipart 제한
 * (spring.servlet.multipart.max-file-size = 5MB)을 거치지 않으므로 따로 본다.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(FakeUserRepositoryConfig.class)
class MasterDataImportUploadLimitTest {

    static final String ADMIN_NO = "00000001";
    static final String BOUNDARY = "----ontrack-test-boundary";

    @LocalServerPort
    int port;

    @Autowired
    InMemoryUserRepository repository;

    @Autowired
    PasswordEncoder passwordEncoder;

    final HttpClient http = HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
            .build();

    @BeforeEach
    void seed() {
        repository.clear();
        repository.seed(ADMIN_NO, passwordEncoder.encode("admin1234"), "관리자", Role.ADMIN, true);
    }

    @Test
    void 실제_서버에서도_5_MiB를_넘는_파일은_413_공통_오류_형식이다() throws Exception {
        String csrf = login();

        HttpResponse<String> tooLarge = upload(new byte[5_242_881], csrf);
        HttpResponse<String> limit = upload(new byte[5_242_880], csrf);

        assertThat(tooLarge.statusCode()).as(tooLarge.body()).isEqualTo(413);
        assertThat(JsonPath.<String>read(tooLarge.body(), "$.code")).isEqualTo("PAYLOAD_TOO_LARGE");
        assertThat(JsonPath.<Integer>read(tooLarge.body(), "$.status")).isEqualTo(413);
        // 딱 5 MiB는 제한 안이다. 내용이 xlsx가 아니라 400
        assertThat(limit.statusCode()).as(limit.body()).isEqualTo(400);
        assertThat(JsonPath.<String>read(limit.body(), "$.errors[0].field")).isEqualTo("file");
    }

    private String login() throws Exception {
        String token = csrf();
        HttpResponse<String> login = http.send(HttpRequest.newBuilder(uri("/api/auth/login"))
                .header("Content-Type", "application/json").header("X-XSRF-TOKEN", token)
                .POST(HttpRequest.BodyPublishers.ofString(
                        "{\"employee_no\":\"" + ADMIN_NO + "\",\"password\":\"admin1234\"}")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(login.statusCode()).as(login.body()).isEqualTo(200);
        return csrf(); // 로그인하면 CSRF 토큰이 바뀐다
    }

    private String csrf() throws Exception {
        HttpResponse<String> res = http.send(HttpRequest.newBuilder(uri("/api/auth/csrf")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        return JsonPath.read(res.body(), "$.token");
    }

    private HttpResponse<String> upload(byte[] file, String csrf) throws Exception {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(("--" + BOUNDARY + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"master.xlsx\"\r\n"
                + "Content-Type: application/octet-stream\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        body.write(file);
        body.write(("\r\n--" + BOUNDARY + "--\r\n").getBytes(StandardCharsets.UTF_8));
        return http.send(HttpRequest.newBuilder(uri("/api/master-data/imports?dry_run=true"))
                .header("Content-Type", "multipart/form-data; boundary=" + BOUNDARY)
                .header("X-XSRF-TOKEN", csrf)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }
}
