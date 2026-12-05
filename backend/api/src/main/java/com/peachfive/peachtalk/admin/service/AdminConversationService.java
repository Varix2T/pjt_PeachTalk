package com.peachfive.peachtalk.admin.service;

import com.peachfive.peachtalk.admin.dto.AdminConversationSummaryResponse;
import com.peachfive.peachtalk.admin.dto.AdminMessagePageResponse;
import com.peachfive.peachtalk.admin.dto.AdminMessagePageResponse.ConversationInfo;
import com.peachfive.peachtalk.admin.dto.AdminMessageResponse;
import com.peachfive.peachtalk.admin.repository.AdminConversationQueryRepository;
import com.peachfive.peachtalk.admin.repository.ConversationMessageStats;
import com.peachfive.peachtalk.character.entity.Character;
import com.peachfive.peachtalk.character.repository.CharacterRepository;
import com.peachfive.peachtalk.chat.entity.Conversation;
import com.peachfive.peachtalk.chat.entity.Message;
import com.peachfive.peachtalk.chat.repository.ConversationRepository;
import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.event.entity.CharacterEvent;
import com.peachfive.peachtalk.event.repository.CharacterEventRepository;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// 관리자 대화 조회 (S15P31C109-341). 읽기 전용이다: 메시지·읽은 위치를 바꾸지 않는다
// 관리자인지는 여기서 보지 않는다. /api/admin/** 경로에서 SecurityConfig·AdminAccessInterceptor가 먼저 막는다 (329)
// 장기기억(ai 스키마)은 읽지 않는다. public 스키마의 대화 원문만 본다
@Service
@Transactional(readOnly = true)
public class AdminConversationService {

    private static final int MAX_SIZE = 100;
    private static final String INVALID_PAGE_MESSAGE = "page는 0 이상, size는 1~" + MAX_SIZE + " 사이로 보내 주세요.";

    private final AdminConversationQueryRepository queryRepository;
    private final ConversationRepository conversationRepository;
    private final CharacterRepository characterRepository;
    private final MemberRepository memberRepository;
    private final CharacterEventRepository characterEventRepository;

    public AdminConversationService(AdminConversationQueryRepository queryRepository,
                                    ConversationRepository conversationRepository,
                                    CharacterRepository characterRepository,
                                    MemberRepository memberRepository,
                                    CharacterEventRepository characterEventRepository) {
        this.queryRepository = queryRepository;
        this.conversationRepository = conversationRepository;
        this.characterRepository = characterRepository;
        this.memberRepository = memberRepository;
        this.characterEventRepository = characterEventRepository;
    }

    // 회원의 대화방 목록. 최근에 대화한 방이 먼저, 메시지가 없는 방은 뒤에 온다
    // 대화방은 회원 × 캐릭터마다 하나라 많지 않다. 그래서 쪽을 나누지 않고, 수·시각은 한 번의 조회로 센다
    public List<AdminConversationSummaryResponse> getMemberConversations(Long memberId) {
        if (!memberRepository.existsById(memberId)) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        List<Conversation> conversations = conversationRepository.findByMemberId(memberId);
        if (conversations.isEmpty()) {
            return List.of();
        }

        Map<Long, ConversationMessageStats> statsByConversation = queryRepository
                .findMessageStats(conversations.stream().map(Conversation::getId).toList()).stream()
                .collect(Collectors.toMap(ConversationMessageStats::conversationId, Function.identity()));
        Map<Long, String> characterNames = characterRepository
                .findAllById(conversations.stream().map(Conversation::getCharacterId).collect(Collectors.toSet()))
                .stream()
                .collect(Collectors.toMap(Character::getId, Character::getName));

        return conversations.stream()
                .map(conversation -> {
                    ConversationMessageStats stats = statsByConversation.get(conversation.getId());
                    return new AdminConversationSummaryResponse(
                            conversation.getId(),
                            conversation.getCharacterId(),
                            characterNames.get(conversation.getCharacterId()),
                            stats == null ? 0 : stats.messageCount(),
                            stats == null ? null : stats.lastMessageAt(),
                            conversation.getCreatedAt());
                })
                .sorted(Comparator
                        .comparing(AdminConversationSummaryResponse::lastMessageAt,
                                Comparator.nullsLast(Comparator.<OffsetDateTime>reverseOrder()))
                        .thenComparing(AdminConversationSummaryResponse::id, Comparator.reverseOrder()))
                .toList();
    }

    // 대화방의 메시지. 최신 메시지가 먼저다 (page 0이 가장 최근). 차단된 메시지도 포함한다
    // page는 0부터, size는 1~100 (범위 밖이면 400, 잘라내지 않는다)
    public AdminMessagePageResponse getMessages(Long conversationId, int page, int size) {
        if (page < 0 || size < 1 || size > MAX_SIZE) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, INVALID_PAGE_MESSAGE);
        }
        Conversation conversation = conversationRepository.findById(conversationId)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));

        Page<Message> messages = queryRepository.findByConversationId(
                conversationId, PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "id")));

        // 이 쪽에 나온 메시지 중 선제발화로 보낸 것을 한 번에 찾는다
        Set<Long> proactiveIds = messages.isEmpty()
                ? Set.of()
                : new HashSet<>(queryRepository.findProactiveMessageIds(
                        messages.stream().map(Message::getId).toList()));

        // 캐릭터 이벤트로 보낸 메시지의 이벤트 제목도 한 번에 읽는다 (418)
        List<Long> eventIds = messages.stream()
                .map(Message::getCharacterEventId).filter(Objects::nonNull).distinct().toList();
        Map<Long, AdminMessageResponse.Event> events = eventIds.isEmpty()
                ? Map.of()
                : characterEventRepository.findAllById(eventIds).stream()
                        .collect(Collectors.toMap(CharacterEvent::getId,
                                event -> new AdminMessageResponse.Event(event.getId(), event.getTitle())));

        List<AdminMessageResponse> items = messages.stream()
                .map(message -> AdminMessageResponse.of(message, proactiveIds.contains(message.getId()),
                        message.getCharacterEventId() == null ? null : events.get(message.getCharacterEventId())))
                .toList();

        return new AdminMessagePageResponse(toInfo(conversation), items, page, size, messages.getTotalElements());
    }

    // 대화방은 회원·캐릭터를 외래키로 참조하므로 둘 다 반드시 있다 (회원은 탈퇴해도 행이 남는다)
    private ConversationInfo toInfo(Conversation conversation) {
        String nickname = memberRepository.findById(conversation.getMemberId())
                .map(Member::getNickname).orElse(null);
        String characterName = characterRepository.findById(conversation.getCharacterId())
                .map(Character::getName).orElse(null);
        return new ConversationInfo(conversation.getId(), conversation.getMemberId(), nickname,
                conversation.getCharacterId(), characterName);
    }
}
