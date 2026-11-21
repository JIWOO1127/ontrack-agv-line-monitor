package com.sfaas3.team3.fms.journal.domain;

import java.time.Instant;
import java.util.List;

/**
 * FMS 가 OnTrack 에 보낸 배차 기록(fms/task·fms/assignment) 보관소(T3-73). OnTrack 이 오래 꺼져 있다 켜지면
 * resync-request 의 since 이후 기록을 원래 토픽 그대로 다시 보낸다. 외부 저장소(Redis)는 이 인터페이스 뒤에 둔다.
 */
public interface FmsJournal {

    /** @param ts FMS 시계로 본 발행 시각 */
    record Entry(String topic, String payload, Instant ts) {}

    void append(String topic, String payload, Instant ts);

    /** since 와 같거나 뒤의 기록, 오래된 순. since 가 null 이면 보관분 전부. */
    List<Entry> since(Instant since);

    /** before 보다 앞의 기록을 지운다(보관 기간). */
    void trim(Instant before);

    /** 꺼짐(기본): 아무것도 남기지 않는다. */
    FmsJournal NOOP = new FmsJournal() {
        @Override
        public void append(String topic, String payload, Instant ts) { }

        @Override
        public List<Entry> since(Instant since) {
            return List.of();
        }

        @Override
        public void trim(Instant before) { }
    };
}
