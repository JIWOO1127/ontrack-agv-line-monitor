package com.sfaas3.team3.plan.domain;

import java.util.List;

/** 한 CSV 레코드. 따옴표 안의 줄바꿈은 레코드 순번을 늘리지 않는다. */
public record CsvRecord(int number, List<String> fields) {
    public CsvRecord {
        fields = List.copyOf(fields);
    }
}
