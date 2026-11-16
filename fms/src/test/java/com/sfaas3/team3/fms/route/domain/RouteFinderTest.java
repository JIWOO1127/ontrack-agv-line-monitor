package com.sfaas3.team3.fms.route.domain;

import static org.junit.jupiter.api.Assertions.*;

import com.sfaas3.team3.fms.TestWorld;
import com.sfaas3.team3.fms.masterdata.domain.Edge;
import com.sfaas3.team3.fms.masterdata.domain.Graph;
import java.util.List;
import org.junit.jupiter.api.Test;

class RouteFinderTest {

    @Test
    void shortestPathOnTheFactoryGraph() {
        RouteFinder f = new TestWorld().routes;
        Route r = f.find("P1", "N_S1", "BODY");
        assertEquals(List.of("P1", "J1", "J2", "N_S1"), r.nodePath());
        assertEquals(19.0, r.lengthM(), 1e-9);
    }

    @Test
    void prefersTheShorterOfTwoAlternatives() {
        Graph g = Graph.builder().addBidirectional("A", "D", 5, null).addBidirectional("A", "B", 1, null)
                .addBidirectional("B", "D", 1, null).build();
        Route r = new RouteFinder(g).find("A", "D", null);
        assertEquals(List.of("A", "B", "D"), r.nodePath());
        assertEquals(2.0, r.lengthM(), 1e-9);
    }

    @Test
    void tieBreakIsDeterministicBySmallerPredecessorId() {
        Graph g = Graph.builder().addBidirectional("A", "C", 1, null).addBidirectional("C", "D", 1, null)
                .addBidirectional("A", "B", 1, null).addBidirectional("B", "D", 1, null).build();
        RouteFinder f = new RouteFinder(g);
        for (int i = 0; i < 20; i++) {
            assertEquals(List.of("A", "B", "D"), f.find("A", "D", null).nodePath());
        }
    }

    @Test
    void edgesAreDirected() {
        Graph g = Graph.builder().addEdge("A", "B", 3, null).build();
        RouteFinder f = new RouteFinder(g);
        assertEquals(3.0, f.find("A", "B", null).lengthM(), 1e-9);
        assertThrows(RouteException.NoRoute.class, () -> f.find("B", "A", null));
    }

    @Test
    void onlyEdgesOfTheSameNetworkAreUsed() {
        RouteFinder f = new TestWorld().routes;
        // N_BF 에서 PX 로 가는 길은 부품 통로망뿐 — 차체 AGV 는 못 간다
        assertThrows(RouteException.NoRoute.class, () -> f.find("N_BF", "PX", "BODY"));
        assertEquals(1.0, f.find("N_BF", "PX", "PARTS").lengthM(), 1e-9);
        // 통로망을 지정하지 않으면 전체를 쓴다
        assertEquals(1.0, f.find("N_BF", "PX", null).lengthM(), 1e-9);
    }

    @Test
    void edgeWithoutNetworkIsUsableByEveryNetwork() {
        Graph g = Graph.builder().addEdge("A", "B", 2, null).build();
        assertEquals(2.0, new RouteFinder(g).find("A", "B", "ANY").lengthM(), 1e-9);
    }

    @Test
    void sameNodeIsAZeroLengthRoute() {
        Route r = new TestWorld().routes.find("J1", "J1", "BODY");
        assertEquals(List.of("J1"), r.nodePath());
        assertEquals(0.0, r.lengthM(), 0.0);
    }

    @Test
    void unknownNodesAreReportedByName() {
        RouteFinder f = new TestWorld().routes;
        assertEquals("GHOST", assertThrows(RouteException.UnknownNode.class, () -> f.find("GHOST", "J1", "BODY")).node());
        assertEquals("NOPE", assertThrows(RouteException.UnknownNode.class, () -> f.find("J1", "NOPE", "BODY")).node());
    }

    @Test
    void disconnectedNodeHasNoRoute() {
        RouteFinder f = new TestWorld().routes;
        assertThrows(RouteException.NoRoute.class, () -> f.find("ISLAND", "J1", "BODY"));
        assertThrows(RouteException.NoRoute.class, () -> f.find("J1", "ISLAND", "BODY"));
    }

    @Test
    void invalidEdgeLengthIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new Edge("A", "B", -1, null));
        assertThrows(IllegalArgumentException.class, () -> new Edge("A", "B", Double.NaN, null));
        assertDoesNotThrow(() -> new Edge("A", "B", 0, null));
    }
}
