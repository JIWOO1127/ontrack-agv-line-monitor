package com.sfaas3.team3.alert.repository;

import com.sfaas3.team3.alert.domain.LineMarginSample;
import java.time.Instant;
import java.util.List;

/** 여유시간 이력 저장소 (V10 line_margin_sample, T3-100). 시험에서는 메모리 가짜로 바꾼다 (AGENTS.md §5) */
public interface LineMarginRepository {

    /** 같은 at이 이미 있으면 아무것도 하지 않는다(처음 값이 남는다) */
    void insert(LineMarginSample sample);

    /** from 포함, to 제외, at 오름차순 */
    List<LineMarginSample> findBetween(Instant from, Instant to);
}
