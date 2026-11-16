package com.sfaas3.team3.user.repository;

import com.sfaas3.team3.user.domain.Role;
import com.sfaas3.team3.user.domain.User;
import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongConsumer;

/**
 * 테스트용 가짜 UserRepository. DB 없이 Service·API 규칙을 확인한다.
 * 제안 스키마의 UNIQUE(employee_no)와 ON CONFLICT DO NOTHING 동작을 흉내 낸다.
 * (ADMIN 1명 부분 인덱스는 흉내 내지 않는다: "ADMIN 2명" 상황을 테스트에서 만들기 위해.)
 */
public class InMemoryUserRepository implements UserRepository {

    private final Map<String, User> byEmployeeNo = new ConcurrentHashMap<>();
    private final AtomicLong sequence = new AtomicLong();
    private volatile LongConsumer afterLastLoginUpdate = id -> { };

    @Override
    public Optional<User> findByEmployeeNo(String employeeNo) {
        return Optional.ofNullable(byEmployeeNo.get(employeeNo));
    }

    @Override
    public long countByRole(Role role) {
        return byEmployeeNo.values().stream().filter(u -> u.role() == role).count();
    }

    @Override
    public List<UserSummary> findSummariesByRole(Role role, int limit, long offset) {
        return byEmployeeNo.values().stream()
                .filter(u -> u.role() == role)
                .sorted(Comparator.comparing(User::employeeNo))
                .skip(offset)
                .limit(limit)
                .map(u -> new UserSummary(u.employeeNo(), u.name(), u.active(), u.createdAt(), u.lastLoginAt()))
                .toList();
    }

    @Override
    public synchronized Optional<User> insertIfAbsent(NewUser newUser) {
        if (byEmployeeNo.containsKey(newUser.employeeNo())) {
            return Optional.empty();
        }
        OffsetDateTime now = OffsetDateTime.now();
        User user = new User(sequence.incrementAndGet(), newUser.employeeNo(), newUser.passwordHash(),
                newUser.name(), newUser.role(), true, newUser.createdBy(), now, newUser.createdBy(), now, null);
        byEmployeeNo.put(user.employeeNo(), user);
        return Optional.of(user);
    }

    @Override
    public void updateLastLoginAt(long id) {
        findById(id).ifPresent(u -> byEmployeeNo.put(u.employeeNo(), new User(u.id(), u.employeeNo(),
                u.passwordHash(), u.name(), u.role(), u.active(), u.createdBy(), u.createdAt(), u.updatedBy(),
                u.updatedAt(), OffsetDateTime.now())));
        afterLastLoginUpdate.accept(id);
    }

    @Override
    public Optional<User> updateActiveOfOperator(long id, boolean active, long updatedBy) {
        Optional<User> found = findById(id).filter(u -> u.role() == Role.OPERATOR);
        found.ifPresent(u -> byEmployeeNo.put(u.employeeNo(), new User(u.id(), u.employeeNo(), u.passwordHash(),
                u.name(), u.role(), active, u.createdBy(), u.createdAt(), updatedBy, OffsetDateTime.now(),
                u.lastLoginAt())));
        return found.map(u -> byEmployeeNo.get(u.employeeNo()));
    }

    // ---- 테스트 준비용 ----

    /** 규칙 검사 없이 바로 넣는다(예: ADMIN 2명 상황 만들기). */
    public User seed(String employeeNo, String passwordHash, String name, Role role, boolean active) {
        OffsetDateTime now = OffsetDateTime.now();
        User user = new User(sequence.incrementAndGet(), employeeNo, passwordHash, name, role, active,
                null, now, null, now, null);
        byEmployeeNo.put(employeeNo, user);
        return user;
    }

    public List<User> all() {
        return List.copyOf(byEmployeeNo.values());
    }

    public void clear() {
        byEmployeeNo.clear();
        afterLastLoginUpdate = id -> { };
    }

    /**
     * 로그인 처리 중(활성 상태 확인 뒤, 세션 저장 전)에 끼어들 동작. 로그인과 비활성화가 겹치는 경우를 재현할 때 쓴다.
     * clear()가 원래대로 되돌린다.
     */
    public void onLastLoginUpdated(LongConsumer hook) {
        afterLastLoginUpdate = hook;
    }

    private Optional<User> findById(long id) {
        return byEmployeeNo.values().stream().filter(u -> u.id() == id).findFirst();
    }
}
