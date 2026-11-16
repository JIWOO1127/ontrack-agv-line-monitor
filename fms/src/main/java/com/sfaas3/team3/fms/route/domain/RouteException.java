package com.sfaas3.team3.fms.route.domain;

/** 경로를 구할 수 없는 경우의 기반 예외. 호출 측(배차)이 "대기"로 처리한다. */
public class RouteException extends RuntimeException {
    public RouteException(String message) {
        super(message);
    }

    /** 그래프에 없는 노드. */
    public static final class UnknownNode extends RouteException {
        private final String node;

        public UnknownNode(String node) {
            super("그래프에 없는 노드: " + node);
            this.node = node;
        }

        public String node() {
            return node;
        }
    }

    /** 노드는 있으나 이어진 경로가 없음(끊긴 경로, 통로망 불일치 포함). */
    public static final class NoRoute extends RouteException {
        public NoRoute(String from, String to) {
            super("경로 없음: " + from + " → " + to);
        }
    }
}
