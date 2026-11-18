package com.sfaas3.team3.masterdata.domain;

import java.time.Instant;
import java.util.Objects;

/**
 * 기준정보 버전 저장소에 적용을 요청하는 변경 후보 하나. Excel 반영(IMPORT)과 행 편집(EDIT)이 같은 모양으로 만든다.
 * data는 MasterDataValidator 검사를 통과한 16개 시트 전체다(행 편집도 바뀐 행만이 아니라 전체 후보를 만든다).
 *
 * @param expectedVersion If-Match 버전. 저장소의 지금 버전과 다르면 내용이 같아도 충돌이다
 * @param data            검사를 통과한 기준정보 전체
 * @param appliedAt       새 버전이 만들어질 때 쓸 적용 시각
 * @param source          IMPORT / EDIT (FILE은 시작 적재만 쓴다)
 * @param appliedBy       요청한 사용자 id(users.id). 없으면 null
 * @param fileSha256      IMPORT일 때 올린 파일 SHA-256(소문자 16진수 64자). 없으면 null
 * @param rowAudit        행 편집일 때 행위·시트·행 키. Excel 반영이면 null
 */
public record MasterDataChange(long expectedVersion, MasterDataSet data, Instant appliedAt, MasterDataSource source,
        Long appliedBy, String fileSha256, RowAudit rowAudit) {

    /** 기존 Excel 반영·저장소 호출 호환용. */
    public MasterDataChange(long expectedVersion, MasterDataSet data, Instant appliedAt, MasterDataSource source,
            Long appliedBy, String fileSha256) {
        this(expectedVersion, data, appliedAt, source, appliedBy, fileSha256, null);
    }

    public MasterDataChange {
        Objects.requireNonNull(data, "data");
        Objects.requireNonNull(appliedAt, "appliedAt");
        Objects.requireNonNull(source, "source");
    }

    /** 감사 응답에 원본 행 전체를 싣지 않고 행 하나를 식별하는 최소 메타데이터. */
    public record RowAudit(String action, String sheet, String rowKey) {

        public RowAudit {
            if (action == null || action.isBlank()) {
                throw new IllegalArgumentException("감사 행위가 비어 있다");
            }
            if (sheet == null || sheet.isBlank()) {
                throw new IllegalArgumentException("감사 시트가 비어 있다");
            }
            if (rowKey == null || rowKey.isBlank()) {
                throw new IllegalArgumentException("감사 행 키가 비어 있다");
            }
        }
    }
}
