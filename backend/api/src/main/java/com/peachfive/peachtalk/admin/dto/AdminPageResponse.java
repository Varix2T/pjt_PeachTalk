package com.peachfive.peachtalk.admin.dto;

import java.util.List;

// 관리자 목록 응답의 공통 모양 (S15P31C109-342)
// page: 0부터, size: 요청한 크기, totalElements: 조건에 맞는 전체 건수 (화면이 쪽 번호를 그리는 데 쓴다)
public record AdminPageResponse<T>(List<T> items, int page, int size, long totalElements) {
}
