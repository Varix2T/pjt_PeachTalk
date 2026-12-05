package com.peachfive.peachtalk.chat.controller;

import com.peachfive.peachtalk.chat.dto.ChatContextResponse;
import com.peachfive.peachtalk.chat.dto.ChatSessionResponse;
import com.peachfive.peachtalk.chat.dto.MessagePageResponse;
import com.peachfive.peachtalk.chat.dto.ReadRequest;
import com.peachfive.peachtalk.chat.dto.ReadResponse;
import com.peachfive.peachtalk.chat.dto.SendMessageRequest;
import com.peachfive.peachtalk.chat.dto.SendMessageResponse;
import com.peachfive.peachtalk.chat.service.ChatHistoryService;
import com.peachfive.peachtalk.chat.service.ChatListService;
import com.peachfive.peachtalk.chat.service.ChatReadService;
import com.peachfive.peachtalk.chat.service.ChatSearchService;
import com.peachfive.peachtalk.chat.service.ChatService;
import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.common.security.LoginMember;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 채팅. GET /api/chats (대화 목록), POST /api/chats/{characterId} (대화방 열기),
 * POST /api/chats/{characterId}/messages (전송), GET /api/chats/{characterId}/messages (이력),
 * GET /api/chats/{characterId}/messages/search (검색),
 * GET /api/chats/{characterId}/messages/{messageId}/context (검색 결과 주변 대화),
 * PATCH /api/chats/{characterId}/read (읽음 처리)
 */
@RestController
@RequestMapping("/chats")
public class ChatController {

    private final ChatService chatService;
    private final ChatHistoryService chatHistoryService;
    private final ChatReadService chatReadService;
    private final ChatListService chatListService;
    private final ChatSearchService chatSearchService;
    // TODO(S15P31C109-91): 회원가입 병합 후 삭제. 토큰 없이 부를 때 쓸 로컬 테스트용 회원 ID
    private final Long testMemberId;

    public ChatController(ChatService chatService, ChatHistoryService chatHistoryService,
                          ChatReadService chatReadService, ChatListService chatListService,
                          ChatSearchService chatSearchService,
                          @Value("${peachtalk.chat.test-member-id:#{null}}") Long testMemberId) {
        this.chatService = chatService;
        this.chatHistoryService = chatHistoryService;
        this.chatReadService = chatReadService;
        this.chatListService = chatListService;
        this.chatSearchService = chatSearchService;
        this.testMemberId = testMemberId;
    }

    @GetMapping
    public List<ChatSessionResponse> getChats(@AuthenticationPrincipal LoginMember loginMember) {
        return chatListService.getChats(resolveMemberId(loginMember));
    }

    @PostMapping("/{characterId}")
    public ChatSessionResponse openChat(@AuthenticationPrincipal LoginMember loginMember,
                                        @PathVariable Long characterId) {
        return chatListService.open(resolveMemberId(loginMember), characterId);
    }

    @PostMapping("/{characterId}/messages")
    public SendMessageResponse sendMessage(@AuthenticationPrincipal LoginMember loginMember,
                                           @PathVariable Long characterId,
                                           @Valid @RequestBody SendMessageRequest request) {
        return chatService.sendMessage(resolveMemberId(loginMember), characterId, request);
    }

    @GetMapping("/{characterId}/messages")
    public MessagePageResponse getMessages(@AuthenticationPrincipal LoginMember loginMember,
                                           @PathVariable Long characterId,
                                           @RequestParam(required = false) Long cursor,
                                           @RequestParam(required = false) Long after,
                                           @RequestParam(required = false) Integer limit) {
        return chatHistoryService.getMessages(resolveMemberId(loginMember), characterId, cursor, after, limit);
    }

    @GetMapping("/{characterId}/messages/{messageId}/context")
    public ChatContextResponse getContext(@AuthenticationPrincipal LoginMember loginMember,
                                          @PathVariable Long characterId,
                                          @PathVariable Long messageId,
                                          @RequestParam(required = false) Integer limit) {
        return chatHistoryService.getContext(resolveMemberId(loginMember), characterId, messageId, limit);
    }

    @GetMapping("/{characterId}/messages/search")
    public MessagePageResponse searchMessages(@AuthenticationPrincipal LoginMember loginMember,
                                              @PathVariable Long characterId,
                                              @RequestParam String q,
                                              @RequestParam(required = false) Long cursor,
                                              @RequestParam(required = false) Integer limit) {
        return chatSearchService.search(resolveMemberId(loginMember), characterId, q, cursor, limit);
    }

    @PatchMapping("/{characterId}/read")
    public ReadResponse markRead(@AuthenticationPrincipal LoginMember loginMember,
                                 @PathVariable Long characterId,
                                 @Valid @RequestBody ReadRequest request) {
        return chatReadService.markRead(resolveMemberId(loginMember), characterId, request.lastReadMessageId());
    }

    private Long resolveMemberId(LoginMember loginMember) {
        if (loginMember != null) {
            return loginMember.memberId();
        }
        if (testMemberId != null) {
            return testMemberId;
        }
        throw new BusinessException(ErrorCode.UNAUTHORIZED);
    }
}
