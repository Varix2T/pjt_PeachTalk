package com.peachfive.peachtalk.admin.service;

import com.peachfive.peachtalk.admin.dto.AdminPageResponse;
import com.peachfive.peachtalk.admin.dto.AdminProactivePlanResponse;
import com.peachfive.peachtalk.admin.repository.AdminProactivePlanQuery;
import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.proactive.entity.ProactivePlanStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// 관리자 선제발화 계획·발송 내역 조회 (S15P31C109-362). 읽기 전용이다: 계획 취소·즉시 발송은 하지 않는다
// 관리자인지는 여기서 보지 않는다. /api/admin/** 경로에서 SecurityConfig·AdminAccessInterceptor가 먼저 막는다 (329)
@Service
@Transactional(readOnly = true)
public class AdminProactivePlanService {

    private static final int MAX_SIZE = 100;
    private static final String INVALID_PAGE_MESSAGE = "page는 0 이상, size는 1~" + MAX_SIZE + " 사이로 보내 주세요.";

    private final AdminProactivePlanQuery planQuery;

    public AdminProactivePlanService(AdminProactivePlanQuery planQuery) {
        this.planQuery = planQuery;
    }

    // status가 없으면 보낼 예정(PLANNED)인 계획을 보여 준다
    public AdminPageResponse<AdminProactivePlanResponse> getPlans(ProactivePlanStatus status, int page, int size) {
        if (page < 0 || size < 1 || size > MAX_SIZE) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, INVALID_PAGE_MESSAGE);
        }
        ProactivePlanStatus target = status == null ? ProactivePlanStatus.PLANNED : status;
        return new AdminPageResponse<>(planQuery.find(target, page, size), page, size, planQuery.count(target));
    }
}
