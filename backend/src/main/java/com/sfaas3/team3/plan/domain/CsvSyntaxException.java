package com.sfaas3.team3.plan.domain;

public class CsvSyntaxException extends IllegalArgumentException {
    private final int recordNumber;

    public CsvSyntaxException(int recordNumber, String reason) {
        super(recordNumber + "행: " + reason);
        this.recordNumber = recordNumber;
    }

    public int recordNumber() {
        return recordNumber;
    }
}
