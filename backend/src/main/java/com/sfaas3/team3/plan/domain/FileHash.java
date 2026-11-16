package com.sfaas3.team3.plan.domain;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 같은 파일 판단용 해시 (interface.md §4 "파일 해시로 확인").
 * 올린 바이트 그대로(BOM·줄 끝 포함)의 SHA-256, 소문자 16진수 64자.
 */
public final class FileHash {

    private FileHash() {
    }

    public static String sha256(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            throw new IllegalArgumentException("빈 파일은 해시하지 않는다");
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256을 쓸 수 없다", e); // 모든 JDK에 있다
        }
    }
}
