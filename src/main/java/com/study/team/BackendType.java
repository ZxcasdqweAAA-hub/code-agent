package com.study.team;

public enum BackendType {
    IN_PROCESS("in-process");

    private final String wireValue;

    BackendType(String wireValue) {
        this.wireValue = wireValue;
    }

    public String wireValue() {
        return wireValue;
    }
}
