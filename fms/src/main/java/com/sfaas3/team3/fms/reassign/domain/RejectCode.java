package com.sfaas3.team3.fms.reassign.domain;

/** 수동 재배정 거절 사유(interface.md §3.10 `reject_code`, 제안 상태). */
public enum RejectCode {
    TASK_NOT_FOUND,
    /** COMPLETED·FAILED·CANCELLED, 또는 AGV 가 아직 정해지지 않은 task. */
    TASK_NOT_REASSIGNABLE,
    AGV_NOT_FOUND,
    /** 새 AGV 가 통신 끊김·작업 중·오류·후보 제외(돌아온 AGV)·맞지 않는 종류이거나, 끊긴 기존 AGV 가 §3.9 4-1 조건 밖. */
    AGV_NOT_AVAILABLE,
    /** 기존 AGV 가 적재 중(싣고 있다고 보고했거나, 싣는 단계 이후). */
    LOADED,
    /** 취소가 아직 확인되지 않았다(이미 진행 중인 요청이 있거나, 취소가 시간 안에 끝나지 않았거나, 취소가 실패했다). */
    CANCEL_PENDING,
    STALE_REVISION,
    SAME_AGV
}
