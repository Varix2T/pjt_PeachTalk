package com.peachfive.peachtalk.admin.dto;

// 포토카드 등급 변경 요청 (PATCH /api/admin/photocards/{id}, S15P31C109-381)
public record AdminPhotocardGradeRequest(String gradeCode) {
}
