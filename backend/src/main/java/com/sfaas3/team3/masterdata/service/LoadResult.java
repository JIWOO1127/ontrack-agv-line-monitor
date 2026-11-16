package com.sfaas3.team3.masterdata.service;

/**
 * @param inserted  이번 실행에서 새로 넣은 행 수
 * @param unchanged DB에 이미 같은 값으로 있던 행 수
 */
public record LoadResult(int inserted, int unchanged) {
}
