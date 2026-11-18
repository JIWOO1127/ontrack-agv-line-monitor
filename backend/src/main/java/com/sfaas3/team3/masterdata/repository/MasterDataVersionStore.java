package com.sfaas3.team3.masterdata.repository;

import com.sfaas3.team3.masterdata.domain.MasterDataChange;
import com.sfaas3.team3.masterdata.domain.MasterDataVersion;

/**
 * 버전이 있는 기준정보 저장소. Excel 반영·행 편집(MasterDataChange)과 조회(MasterDataReader)가 같은 것을 쓴다.
 * <ul>
 *   <li>load-to-db=true → JdbcMasterDataVersionStore (master_data_version 표, 재시작해도 유지)</li>
 *   <li>false(기본) → InMemoryMasterDataVersionStore (재시작하면 시작 JSON, 버전 1)</li>
 * </ul>
 *
 * <p>버전 적용 규칙은 {@link #apply} 하나에만 있다. 서비스는 current()로 미리 비교하지 않는다:
 * 비교와 적용 사이에 다른 요청이 끼어들 수 있기 때문이다.
 */
public interface MasterDataVersionStore {

    /** 지금 버전. 검증 응답의 current_version, 버전 목록, 조회에 쓴다. 적용 판단에는 쓰지 않는다 */
    MasterDataVersion current();

    /**
     * 한 번의 원자적 연산으로 아래를 한다. 같은 저장소에 대한 다른 apply와 겹치지 않는다.
     * <ol>
     *   <li>지금 버전 ≠ change.expectedVersion → {@link MasterDataVersionConflictException}. 내용이 같아도 충돌이다</li>
     *   <li>지금 내용 = change.data (16개 시트 행이 모두 같음) → 아무것도 쓰지 않고 지금 버전, changed=false</li>
     *   <li>그 밖 → expectedVersion + 1 버전으로 저장, changed=true</li>
     * </ol>
     * 실패하면 아무것도 바꾸지 않는다. JDBC 구현은 부르는 쪽 트랜잭션 안에서 불러야 한다(밖이면 오류).
     */
    Applied apply(MasterDataChange change);

    /**
     * @param version 적용 뒤의 지금 버전. changed=false면 원래 버전(version·appliedAt 그대로)
     * @param changed 새 버전을 만들었는가. true일 때만 변경 알림을 보낸다
     */
    record Applied(MasterDataVersion version, boolean changed) {
    }
}
