package com.sfaas3.team3.tracking.domain;

import java.time.Instant;

/**
 * 저장된 키트 이벤트(KIT_CONSUMED·KIT_SUPPLIED) 한 건에서 재고에 쓰는 값 (T3-64).
 * 원본은 equip_event_message 행이다. 구역은 들고 있지 않고 equip_id로 기준정보에서 찾는다.
 *
 * @param id    equip_event_message.id. 같은 ts면 작은 쪽(먼저 저장된 것)이 현재값이다
 * @param stock 시뮬레이터가 계산한 처리 직후 잔량. 음수도 그대로
 * @param ts    메시지의 ts. 늦은 쪽이 현재값이다
 */
public record KitEvent(long id, String msgId, String equipId, String kitCode, int stock, Instant ts) {

    /**
     * 이 이벤트가 현재값 other보다 앞서는가: ts가 늦거나, ts가 같고 먼저 저장됐으면(id가 작으면) 앞선다.
     * 받은 순서·커밋 순서와 관계없이 결과가 같아서 재시작 복원(SQL ORDER BY ts DESC, id ASC)과 일치한다.
     */
    public boolean supersedes(KitEvent other) {
        int byTs = ts.compareTo(other.ts);
        return byTs > 0 || (byTs == 0 && id < other.id);
    }
}
