package com.sfaas3.team3.fms.journal;

import com.sfaas3.team3.fms.journal.domain.FmsJournal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** 시험용 journal: 메모리 목록. failNext 를 켜면 다음 append 가 예외를 던진다(Redis 끊김 흉내). */
public final class InMemoryJournal implements FmsJournal {
    private final List<Entry> entries = new ArrayList<>();
    public boolean failNext;

    @Override
    public synchronized void append(String topic, String payload, Instant ts) {
        if (failNext) {
            failNext = false;
            throw new IllegalStateException("journal down");
        }
        entries.add(new Entry(topic, payload, ts));
    }

    @Override
    public synchronized List<Entry> since(Instant since) {
        return entries.stream().filter(e -> since == null || !e.ts().isBefore(since)).toList();
    }

    @Override
    public synchronized void trim(Instant before) {
        entries.removeIf(e -> e.ts().isBefore(before));
    }

    public synchronized List<Entry> all() {
        return new ArrayList<>(entries);
    }
}
