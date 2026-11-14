package com.sfaas3.team3.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sfaas3.team3.common.exception.BusinessException;
import com.sfaas3.team3.common.exception.ErrorCode;
import com.sfaas3.team3.user.domain.Role;
import com.sfaas3.team3.user.domain.User;
import com.sfaas3.team3.user.repository.InMemoryUserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

class UserServiceTest {

    // 테스트 속도를 위해 BCrypt 강도를 최소(4)로 둔다. 운영은 기본값(10).
    final PasswordEncoder encoder = new BCryptPasswordEncoder(4);
    InMemoryUserRepository repository;
    UserService service;
    User admin;

    @BeforeEach
    void setUp() {
        repository = new InMemoryUserRepository();
        service = new UserService(repository, encoder);
        admin = repository.seed("00000001", encoder.encode("admin1234"), "관리자", Role.ADMIN, true);
    }

    @Test
    void 일반_사용자_생성_성공_역할은_USER_비밀번호는_BCrypt_createdBy는_ADMIN_id() {
        User created = service.createUser(admin.id(), "12345678", "홍길동", "user1234");

        assertThat(created.role()).isEqualTo(Role.USER);
        assertThat(created.active()).isTrue();
        assertThat(created.createdBy()).isEqualTo(admin.id());
        assertThat(created.passwordHash()).isNotEqualTo("user1234").startsWith("$2");
        assertThat(encoder.matches("user1234", created.passwordHash())).isTrue();
        assertThat(created.employeeNo()).isEqualTo("12345678");
    }

    @Test
    void 앞자리_0인_사번을_그대로_보존한다() {
        User created = service.createUser(admin.id(), "00012345", "김영", "user1234");

        assertThat(created.employeeNo()).isEqualTo("00012345");
    }

    @Test
    void 같은_사번을_두_번_요청하면_두_번째는_USER_ALREADY_EXISTS_계정은_하나() {
        User first = service.createUser(admin.id(), "12345678", "홍길동", "user1234");

        assertThatThrownBy(() -> service.createUser(admin.id(), "12345678", "다른이름", "other999"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).errorCode())
                .isEqualTo(ErrorCode.USER_ALREADY_EXISTS);

        assertThat(repository.all()).filteredOn(u -> u.employeeNo().equals("12345678")).hasSize(1);
        // 기존 계정의 비밀번호·이름이 바뀌지 않는다.
        User stored = repository.findByEmployeeNo("12345678").orElseThrow();
        assertThat(stored.passwordHash()).isEqualTo(first.passwordHash());
        assertThat(stored.name()).isEqualTo("홍길동");
    }

    @Test
    void ADMIN_사번과_같은_사번으로도_만들_수_없다() {
        assertThatThrownBy(() -> service.createUser(admin.id(), admin.employeeNo(), "홍길동", "user1234"))
                .extracting(e -> ((BusinessException) e).errorCode())
                .isEqualTo(ErrorCode.USER_ALREADY_EXISTS);
        assertThat(repository.countByRole(Role.ADMIN)).isEqualTo(1);
    }

    @Test
    void 비밀번호가_영문_숫자_조건을_만족하지_않으면_생성_실패_저장_안_됨() {
        assertThatThrownBy(() -> service.createUser(admin.id(), "12345678", "홍길동", "onlyletters"))
                .extracting(e -> ((BusinessException) e).errorCode())
                .isEqualTo(ErrorCode.VALIDATION_ERROR);
        assertThatThrownBy(() -> service.createUser(admin.id(), "12345678", "홍길동", "12345678"))
                .extracting(e -> ((BusinessException) e).errorCode())
                .isEqualTo(ErrorCode.VALIDATION_ERROR);

        assertThat(repository.findByEmployeeNo("12345678")).isEmpty();
    }

    @Test
    void 사번_형식이_틀리면_생성_실패() {
        assertThatThrownBy(() -> service.createUser(admin.id(), "1234567", "홍길동", "user1234"))
                .extracting(e -> ((BusinessException) e).errorCode())
                .isEqualTo(ErrorCode.VALIDATION_ERROR);
    }

    @Test
    void USER_비활성화_성공_updatedBy는_ADMIN_id_다시_활성화도_가능() {
        service.createUser(admin.id(), "12345678", "홍길동", "user1234");

        User deactivated = service.changeActive(admin.id(), "12345678", false);
        assertThat(deactivated.active()).isFalse();
        assertThat(deactivated.updatedBy()).isEqualTo(admin.id());

        User reactivated = service.changeActive(admin.id(), "12345678", true);
        assertThat(reactivated.active()).isTrue();
    }

    @Test
    void 같은_비활성화_요청을_두_번_보내도_결과가_같다() {
        service.createUser(admin.id(), "12345678", "홍길동", "user1234");

        assertThat(service.changeActive(admin.id(), "12345678", false).active()).isFalse();
        assertThat(service.changeActive(admin.id(), "12345678", false).active()).isFalse();
    }

    @Test
    void ADMIN_비활성화_시도는_ADMIN_OPERATION_NOT_ALLOWED_상태_그대로() {
        // 유일한 ADMIN = 요청한 관리자 자신이므로, "자기 자신 비활성화" 경로도 여기서 막힌다.
        assertThatThrownBy(() -> service.changeActive(admin.id(), admin.employeeNo(), false))
                .extracting(e -> ((BusinessException) e).errorCode())
                .isEqualTo(ErrorCode.ADMIN_OPERATION_NOT_ALLOWED);

        assertThat(repository.findByEmployeeNo(admin.employeeNo()).orElseThrow().active()).isTrue();
    }

    @Test
    void 없는_사번의_상태_변경은_USER_NOT_FOUND() {
        assertThatThrownBy(() -> service.changeActive(admin.id(), "99999999", false))
                .extracting(e -> ((BusinessException) e).errorCode())
                .isEqualTo(ErrorCode.USER_NOT_FOUND);
    }
}
