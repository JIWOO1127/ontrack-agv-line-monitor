package com.sfaas3.team3.alert.support;

import com.sfaas3.team3.alert.domain.LineMarginSample;
import com.sfaas3.team3.alert.repository.LineMarginRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentSkipListMap;

/**
 * 여유시간 이력 저장소의 메모리 가짜. JdbcLineMarginRepository와 같은 규칙:
 * 같은 at은 처음 값만 남고(ON CONFLICT (at) DO NOTHING), 기간은 from 포함·to 제외, at 오름차순.
 */
public class InMemoryLineMarginRepository implements LineMarginRepository {

    private final ConcurrentSkipListMap<Instant, LineMarginSample> rows = new ConcurrentSkipListMap<>();

    @Override
    public void insert(LineMarginSample sample) {
        rows.putIfAbsent(sample.at(), sample);
    }

    @Override
    public List<LineMarginSample> findBetween(Instant from, Instant to) {
        return new ArrayList<>(rows.subMap(from, true, to, false).values());
    }

    public List<LineMarginSample> rows() {
        return new ArrayList<>(rows.values());
    }
}
