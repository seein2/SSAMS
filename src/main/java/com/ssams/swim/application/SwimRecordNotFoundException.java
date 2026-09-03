package com.ssams.swim.application;

public class SwimRecordNotFoundException extends RuntimeException {
    public SwimRecordNotFoundException() {
        super("swim record not found");
    }
}
