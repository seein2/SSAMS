package com.ssams.content.application;

import java.io.IOException;
import java.io.InputStream;
import java.util.function.Consumer;

/** 검증된 사진 바이트의 저장 경계. 실패해도 저장됐을 수 있는 키는 정리 대상으로 알린다. */
interface NoticeImageFiles {

    void write(String key, byte[] bytes, String contentType, Consumer<String> onCreated) throws IOException;

    InputStream open(String key) throws IOException;

    void delete(String key) throws IOException;
}
