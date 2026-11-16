package com.sfaas3.team3.fms.route.domain;

import java.util.List;

/** 지나갈 노드 목록과 총 길이(m). */
public record Route(List<String> nodePath, double lengthM) {
    public Route {
        nodePath = List.copyOf(nodePath);
    }
}
