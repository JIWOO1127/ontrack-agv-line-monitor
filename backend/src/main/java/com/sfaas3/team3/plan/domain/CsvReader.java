package com.sfaas3.team3.plan.domain;

import java.util.ArrayList;
import java.util.List;

/** 따옴표, 이스케이프된 따옴표 및 줄바꿈을 지원하는 CSV 레코드 읽기. */
public final class CsvReader {

    private enum FieldState { START, UNQUOTED, QUOTED, AFTER_QUOTE }

    private CsvReader() {
    }

    public static List<CsvRecord> read(String csv) {
        List<CsvRecord> records = new ArrayList<>();
        List<String> fields = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        FieldState state = FieldState.START;

        for (int i = 0; i < csv.length(); i++) {
            char current = csv.charAt(i);
            if (state == FieldState.QUOTED) {
                if (current == '"') {
                    state = FieldState.AFTER_QUOTE;
                } else {
                    field.append(current);
                }
            } else if (current == '"') {
                if (state == FieldState.AFTER_QUOTE) {
                    field.append('"');
                } else if (state != FieldState.START) {
                    throw new CsvSyntaxException(records.size() + 1, "따옴표는 값의 맨 앞에서 열어야 합니다.");
                }
                state = FieldState.QUOTED;
            } else if (current == ',' || current == '\r' || current == '\n') {
                fields.add(field.toString());
                field.setLength(0);
                state = FieldState.START;
                if (current != ',') {
                    records.add(new CsvRecord(records.size() + 1, fields));
                    fields.clear();
                    if (current == '\r' && i + 1 < csv.length() && csv.charAt(i + 1) == '\n') {
                        i++;
                    }
                }
            } else if (state == FieldState.AFTER_QUOTE) {
                throw new CsvSyntaxException(records.size() + 1, "닫는 따옴표 뒤에는 쉼표 또는 줄바꿈이 필요합니다.");
            } else {
                field.append(current);
                state = FieldState.UNQUOTED;
            }
        }

        if (state == FieldState.QUOTED) {
            throw new CsvSyntaxException(records.size() + 1, "닫히지 않은 따옴표가 있습니다.");
        }
        if (state != FieldState.START || !fields.isEmpty()) {
            fields.add(field.toString());
            records.add(new CsvRecord(records.size() + 1, fields));
        }
        return List.copyOf(records);
    }
}
