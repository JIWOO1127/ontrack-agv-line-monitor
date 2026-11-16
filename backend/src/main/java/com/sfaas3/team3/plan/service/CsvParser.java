package com.sfaas3.team3.plan.service;

import com.sfaas3.team3.plan.domain.CsvReader;
import com.sfaas3.team3.plan.domain.CsvSyntaxException;
import java.util.List;

final class CsvParser {

    private CsvParser() {
    }

    record CsvRecord(int recordNo, List<String> fields) {
    }

    static final class CsvFormatException extends IllegalArgumentException {
        private final int recordNo;

        CsvFormatException(CsvSyntaxException cause) {
            super(cause.getMessage(), cause);
            recordNo = cause.recordNumber();
        }

        int recordNo() {
            return recordNo;
        }
    }

    static List<CsvRecord> parse(String csv) {
        try {
            return CsvReader.read(csv).stream().map(row -> new CsvRecord(row.number(), row.fields())).toList();
        } catch (CsvSyntaxException e) {
            throw new CsvFormatException(e);
        }
    }
}
