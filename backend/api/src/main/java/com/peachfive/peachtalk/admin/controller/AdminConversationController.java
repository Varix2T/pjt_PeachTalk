package com.peachfive.peachtalk.admin.controller;

import com.peachfive.peachtalk.admin.dto.AdminConversationSummaryResponse;
import com.peachfive.peachtalk.admin.dto.AdminMessagePageResponse;
import com.peachfive.peachtalk.admin.service.AdminConversationService;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 관리자 대화 조회 (S15P31C109-341). 읽기 전용이라 GET만 있다. 메시지 수정·삭제 API는 만들지 않는다.
 * /admin/ 으로 시작하는 경로라 자동으로 관리자 전용이다 (SecurityConfig.ADMIN_PATH_PATTERN, 329).
 * 회원 본인이 쓰는 대화 API는 ChatController(/api/chats)에 그대로 있다.
 */
@RestController
@RequestMapping("/admin")
public class AdminConversationController {

    private final AdminConversationService adminConversationService;

    public AdminConversationController(AdminConversationService adminConversationService) {
        this.adminConversationService = adminConversationService;
    }

    // 회원의 대화방 목록 (회원 상세 화면에서 쓴다)
    @GetMapping("/members/{memberId}/conversations")
    public List<AdminConversationSummaryResponse> getMemberConversations(@PathVariable Long memberId) {
        return adminConversationService.getMemberConversations(memberId);
    }

    // 대화방의 메시지. 최신 메시지가 먼저다 (page 0이 가장 최근)
    @GetMapping("/conversations/{conversationId}/messages")
    public AdminMessagePageResponse getMessages(@PathVariable Long conversationId,
                                                @RequestParam(defaultValue = "0") int page,
                                                @RequestParam(defaultValue = "50") int size) {
        return adminConversationService.getMessages(conversationId, page, size);
    }
}
