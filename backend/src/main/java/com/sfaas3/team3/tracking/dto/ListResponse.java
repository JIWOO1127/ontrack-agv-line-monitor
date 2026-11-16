package com.sfaas3.team3.tracking.dto;

import java.util.List;

/** 목록 응답 {"items":[...],"total":n} (interface.md §4) */
public record ListResponse<T>(List<T> items, int total) {

    public static <T> ListResponse<T> of(List<T> items) {
        return new ListResponse<>(List.copyOf(items), items.size());
    }
}
