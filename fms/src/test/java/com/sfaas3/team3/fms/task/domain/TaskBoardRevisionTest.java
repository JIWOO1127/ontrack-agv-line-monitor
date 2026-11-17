package com.sfaas3.team3.fms.task.domain;

import static com.sfaas3.team3.fms.TestWorld.item;
import static com.sfaas3.team3.fms.TestWorld.plan;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.TestWorld;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * task revision: 바뀔 때마다 오르고, 재시작해도 이전 실행보다 커야 한다.
 * OnTrack·DB 는 같은 task_id 에서 받은 것 이하의 revision 을 반영하지 않는다(`TaskTracker`, `fms_task.revision < EXCLUDED.revision`).
 */
class TaskBoardRevisionTest {
    static final String TASK = "PLAN-1-1-1-L1";
    static final Instant START = Instant.parse("2026-11-17T01:00:00Z");

    final TestWorld w = new TestWorld();

    TaskBoard board(long startRevision) {
        return new TaskBoard(w.clock, w.md.settings().bufferStation(), w.md.settings().inspectionStation(),
                w.md::nodeOfStation, spec -> true, startRevision);
    }

    /** OnTrack 처럼 받은 것 이하의 revision 은 버리고, 반영한 task_id→revision 만 남긴다. */
    /** 내보낸 순간의 task_id 와 revision(Task 는 이후에도 바뀌므로 값을 복사해 둔다). */
    record Msg(String taskId, long revision) {}

    static final class OnTrack {
        final Map<String, Long> seen = new HashMap<>();
        int dropped = 0;

        void receive(Msg m) {
            if (seen.containsKey(m.taskId()) && m.revision() <= seen.get(m.taskId())) {
                dropped++;
                return;
            }
            seen.put(m.taskId(), m.revision());
        }
    }

    static void take(TaskBoard b, List<Msg> out) {
        for (Task t : b.drainChanged()) {
            out.add(new Msg(t.taskId(), t.revision()));
        }
    }

    /** 계획 → 차 연결 → BF 도착 → 배정 → 출발 → 같은 task 반복 갱신. 내보낼 메시지를 순서대로 모은다. */
    static List<Msg> run(TaskBoard b) {
        List<Msg> out = new ArrayList<>();
        b.applyPlan(plan("PLAN-1", 1, item(1, "CARGO", 1, 0)));
        take(b, out);
        b.registerBody("PLAN-1", 1, "PV5-0001");
        take(b, out);
        b.onStep("PV5-0001", "BF", "ARRIVE", null);
        take(b, out);
        b.assign(TASK, "AGV-B01", "S1");
        take(b, out);
        b.onAgvProgress(new AgvProgress("AGV-B01", TASK, "P1", true, false)); // TO_PICKUP
        take(b, out);
        b.markEtaChanged(TASK); // eta 만 바뀐 같은 상태 재발행
        take(b, out);
        b.markEtaChanged(TASK);
        take(b, out);
        return out;
    }

    // ---- 기본 규칙 ----
    @Test
    void firstPlannedMessageAndEveryChangeRaiseTheRevisionByOne() {
        TaskBoard b = board(1);
        b.applyPlan(plan("PLAN-1", 1, item(1, "CARGO", 1, 0)));
        Task l1 = b.task(TASK).orElseThrow();
        assertEquals(2, l1.revision(), "처음 내보내는 PLANNED: 시작 1 + 생성 기록 1");
        b.drainChanged();
        long before = l1.revision();
        b.registerBody("PLAN-1", 1, "PV5-0001");
        assertEquals(before + 1, l1.revision(), "상태가 같아도(차 연결) 오른다");
        b.markEtaChanged(TASK);
        assertEquals(before + 2, l1.revision(), "eta 만 바뀐 재발행도 오른다");
    }

    @Test
    void aStartRevisionBoardStartsEveryTaskAboveItAndKeepsRaising() {
        long start = TaskBoard.startRevisionAt(START);
        TaskBoard b = board(start);
        b.applyPlan(plan("PLAN-1", 1, item(1, "CARGO", 2, 0)));
        assertEquals(4, b.tasks().size());
        assertTrue(b.tasks().stream().allMatch(t -> t.revision() == start + 1), "모든 task 의 첫 발행은 start+1");
        b.drainChanged();
        b.registerBody("PLAN-1", 1, "PV5-0001");
        b.onStep("PV5-0001", "BF", "ARRIVE", null);
        b.assign(TASK, "AGV-B01", "S1");
        assertTrue(b.task(TASK).orElseThrow().revision() > start + 1);
    }

    // ---- 재시작 ----
    @Test
    void afterARestartTheNewRunsMessagesAreAcceptedByOnTrack() {
        OnTrack onTrack = new OnTrack();
        TaskBoard first = board(TaskBoard.startRevisionAt(START));
        run(first).forEach(onTrack::receive);
        assertEquals(0, onTrack.dropped, "처음 실행의 메시지는 모두 반영된다");
        long lastOfFirstRun = onTrack.seen.get(TASK);

        // 1초 뒤, 그리고 같은 초 안에서 250ms 뒤에 다시 시작해도 새 실행의 첫 메시지부터 받아 준다
        for (long gapMs : new long[] {1000, 250}) {
            OnTrack t = new OnTrack();
            t.seen.putAll(onTrack.seen);
            TaskBoard second = board(TaskBoard.startRevisionAt(START.plusMillis(gapMs)));
            List<Msg> sent = run(second);
            assertTrue(sent.size() >= 7);
            sent.forEach(t::receive);
            assertEquals(0, t.dropped, "다시 시작한 뒤 " + gapMs + "ms 지난 실행의 메시지가 버려졌다");
            assertTrue(t.seen.get(TASK) > lastOfFirstRun);
        }
    }

    @Test
    void withoutAStartRevisionARestartIsIgnoredByOnTrack() {
        OnTrack onTrack = new OnTrack();
        run(board(1)).forEach(onTrack::receive);
        List<Msg> again = run(board(1)); // 같은 값에서 다시 시작
        OnTrack afterRestart = new OnTrack();
        afterRestart.seen.putAll(onTrack.seen);
        again.forEach(afterRestart::receive);
        assertTrue(afterRestart.dropped > 0, "예전 방식은 재시작 뒤 메시지를 버리게 만든다(이 시험이 고친 문제)");
    }

    @Test
    void startingWithinTheSameSecondStillDiffersByMilliseconds() {
        Instant a = START.plusMillis(100);
        Instant b = START.plusMillis(600);
        assertEquals(a.getEpochSecond() * 1000, b.getEpochSecond() * 1000, "초×1000 은 같은 초 안의 재시작을 구별하지 못한다");
        assertTrue(TaskBoard.startRevisionAt(b) > TaskBoard.startRevisionAt(a), "밀리초 값은 구별한다");
    }

    // ---- 값의 범위 ----
    @Test
    void theStartRevisionFitsLongJsonAndJavaScriptSafeIntegers() {
        long now = TaskBoard.startRevisionAt(START);
        assertTrue(now > Integer.MAX_VALUE, "int 로는 못 담는다: 받는 쪽(OnTrack DTO)이 Long 이어야 한다");
        assertTrue(now < (1L << 53), "JavaScript 안전 정수 안");
        assertTrue(TaskBoard.startRevisionAt(Instant.parse("2100-01-01T00:00:00Z")) + 1_000_000 < (1L << 53));
        assertFalse(now + 1_000_000 < 0);
    }
}
