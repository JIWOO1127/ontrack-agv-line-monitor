package com.sfaas3.team3.plan.service;

import com.sfaas3.team3.common.exception.ErrorResponse.RowErrorDetail;
import com.sfaas3.team3.plan.domain.PlanLine;
import com.sfaas3.team3.plan.domain.Priority;
import com.sfaas3.team3.plan.domain.ValidatedPlan;
import com.sfaas3.team3.plan.service.CsvParser.CsvFormatException;
import com.sfaas3.team3.plan.service.CsvParser.CsvRecord;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

@Component
public class PlanCsvValidator {

    private static final List<String> COLUMNS = List.of("plan_id", "seq", "spec", "qty", "planned_start", "priority", "note");
    private static final Pattern PLAN_ID = Pattern.compile("[A-Za-z0-9_-]{1,40}");
    private static final Pattern INTEGER = Pattern.compile("[0-9]+");
    private static final Pattern TIME = Pattern.compile("[0-9]{2}:[0-9]{2}:[0-9]{2}");

    static final String FILE_MESSAGE = "투입 계획 CSV 파일을 읽을 수 없습니다.";
    static final String HEADER_MESSAGE = "투입 계획 CSV의 열 이름을 확인해 주세요.";
    static final String EMPTY_FILE = "빈 파일입니다.";
    static final String NO_DATA = "투입 계획 데이터 행이 없습니다.";
    static final String NOT_UTF8 = "UTF-8로 저장해 주세요.";
    static final String REQUIRED = "필수 값입니다.";
    static final String NOT_POSITIVE_INT = "1 이상의 정수여야 합니다.";
    static final String BAD_PLAN_ID = "영문, 숫자, 하이픈, 밑줄을 사용해 40자 이하로 입력해 주세요.";
    static final String BAD_TIME = "HH:mm:ss 형식의 올바른 시각이어야 합니다.";
    static final String BAD_PRIORITY = "우선순위는 보통 또는 긴급이어야 합니다.";

    public PlanCheck validate(byte[] bytes, Set<String> specs) {
        String csv;
        try {
            csv = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            return fileError(NOT_UTF8);
        }
        if (csv.startsWith("\uFEFF")) {
            csv = csv.substring(1);
        }
        if (csv.isBlank()) {
            return fileError(EMPTY_FILE);
        }

        List<CsvRecord> records;
        try {
            records = CsvParser.parse(csv);
        } catch (CsvFormatException e) {
            return fileError(e.getMessage());
        }
        List<RowErrorDetail> errors = new ArrayList<>();
        Map<String, Integer> header = readHeader(records.getFirst().fields(), errors);
        if (!errors.isEmpty()) {
            return new PlanCheck(null, errors, HEADER_MESSAGE);
        }

        String planId = null;
        Map<Integer, Integer> seqRows = new HashMap<>();
        List<PlanLine> lines = new ArrayList<>();
        for (CsvRecord record : records.subList(1, records.size())) {
            List<String> fields = record.fields();
            int row = record.recordNo();
            if (fields.stream().allMatch(String::isBlank)) {
                continue;
            }
            if (fields.size() != COLUMNS.size()) {
                errors.add(new RowErrorDetail(row, "file", "열 개수가 7개가 아닙니다 (" + fields.size() + "개)"));
                continue;
            }

            int errorsBefore = errors.size();
            String rowPlanId = value(fields, header, "plan_id");
            if (rowPlanId.isEmpty()) {
                errors.add(new RowErrorDetail(row, "plan_id", REQUIRED));
            } else if (!PLAN_ID.matcher(rowPlanId).matches()) {
                errors.add(new RowErrorDetail(row, "plan_id", BAD_PLAN_ID));
            } else if (planId == null) {
                planId = rowPlanId;
            } else if (!planId.equals(rowPlanId)) {
                errors.add(new RowErrorDetail(row, "plan_id",
                        "한 파일에는 계획 하나만 올립니다. 첫 행의 plan_id(" + planId + ")와 다릅니다"));
            }

            int seq = positiveInteger(row, "seq", value(fields, header, "seq"), errors);
            if (seq != 0) {
                Integer previous = seqRows.putIfAbsent(seq, row);
                if (previous != null) {
                    errors.add(new RowErrorDetail(row, "seq", "순번이 " + previous + "행과 겹칩니다 (" + seq + ")"));
                }
            }

            String spec = value(fields, header, "spec");
            if (spec.isEmpty()) {
                errors.add(new RowErrorDetail(row, "spec", REQUIRED));
            } else if (!specs.contains(spec)) {
                errors.add(new RowErrorDetail(row, "spec", "사양 시트에 없는 사양입니다 (" + spec + ")"));
            }
            int qty = positiveInteger(row, "qty", value(fields, header, "qty"), errors);
            LocalTime plannedStart = time(row, value(fields, header, "planned_start"), errors);
            Priority priority = Priority.fromCsv(value(fields, header, "priority")).orElse(null);
            if (priority == null) {
                errors.add(new RowErrorDetail(row, "priority", BAD_PRIORITY));
            }
            if (errors.size() == errorsBefore) {
                lines.add(new PlanLine(row, seq, spec, qty, plannedStart, priority, fields.get(header.get("note"))));
            }
        }

        if (!errors.isEmpty()) {
            long rows = errors.stream().map(RowErrorDetail::row).distinct().count();
            return new PlanCheck(null, errors, "투입 계획에 틀린 행이 " + rows + "개 있습니다");
        }
        if (lines.isEmpty()) {
            return fileError(NO_DATA);
        }
        return new PlanCheck(new ValidatedPlan(planId, lines), List.of(), null);
    }

    private static PlanCheck fileError(String reason) {
        return new PlanCheck(null, List.of(new RowErrorDetail(null, "file", reason)), FILE_MESSAGE);
    }

    private static Map<String, Integer> readHeader(List<String> fields, List<RowErrorDetail> errors) {
        Map<String, Integer> indices = new HashMap<>();
        for (int i = 0; i < fields.size(); i++) {
            String field = fields.get(i);
            if (!COLUMNS.contains(field)) {
                errors.add(new RowErrorDetail(1, field, "양식에 없는 열입니다: " + field));
            } else if (indices.putIfAbsent(field, i) != null) {
                errors.add(new RowErrorDetail(1, field, "같은 열이 두 번 있습니다: " + field));
            }
        }
        for (String column : COLUMNS) {
            if (!indices.containsKey(column)) {
                errors.add(new RowErrorDetail(1, column, "없는 열: " + column));
            }
        }
        return indices;
    }

    private static String value(List<String> fields, Map<String, Integer> header, String column) {
        return fields.get(header.get(column)).strip();
    }

    private static int positiveInteger(int row, String field, String value, List<RowErrorDetail> errors) {
        if (value.isEmpty()) {
            errors.add(new RowErrorDetail(row, field, REQUIRED));
            return 0;
        }
        if (INTEGER.matcher(value).matches()) {
            try {
                int parsed = Integer.parseInt(value);
                if (parsed > 0) {
                    return parsed;
                }
            } catch (NumberFormatException e) {
                // Representing the value in a plan row would overflow an int.
            }
        }
        errors.add(new RowErrorDetail(row, field, NOT_POSITIVE_INT));
        return 0;
    }

    private static LocalTime time(int row, String value, List<RowErrorDetail> errors) {
        if (value.isEmpty()) {
            return null;
        }
        if (TIME.matcher(value).matches()) {
            try {
                return LocalTime.parse(value);
            } catch (DateTimeParseException e) {
                // All fields must represent a time within the day.
            }
        }
        errors.add(new RowErrorDetail(row, "planned_start", BAD_TIME));
        return null;
    }
}
