package com.peachfive.peachtalk.admin.service;

import com.peachfive.peachtalk.admin.dto.AdminCharacterEventCreateRequest;
import com.peachfive.peachtalk.admin.dto.AdminCharacterEventResponse;
import com.peachfive.peachtalk.admin.dto.AdminCharacterEventResponse.Delivery;
import com.peachfive.peachtalk.admin.dto.AdminCharacterEventUpdateRequest;
import com.peachfive.peachtalk.admin.repository.AdminCharacterEventQuery;
import com.peachfive.peachtalk.character.entity.Character;
import com.peachfive.peachtalk.character.repository.CharacterRepository;
import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.event.entity.CharacterEvent;
import com.peachfive.peachtalk.event.repository.CharacterEventRepository;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// 관리자 캐릭터 이벤트 메시지 등록·수정·취소·목록 (S15P31C109-418, 설계: backend/docs/character-event-message.md)
// 보내는 것은 배치 서버다. 여기서는 보낼 예정(SCHEDULED)인 이벤트만 만들고 고친다
// 관리자인지는 여기서 보지 않는다. /api/admin/** 경로에서 먼저 막는다 (329)
@Service
public class AdminCharacterEventService {

    private static final String HTTPS = "https://";

    private final CharacterEventRepository characterEventRepository;
    private final CharacterRepository characterRepository;
    private final AdminCharacterEventQuery adminCharacterEventQuery;

    public AdminCharacterEventService(CharacterEventRepository characterEventRepository,
                                      CharacterRepository characterRepository,
                                      AdminCharacterEventQuery adminCharacterEventQuery) {
        this.characterEventRepository = characterEventRepository;
        this.characterRepository = characterRepository;
        this.adminCharacterEventQuery = adminCharacterEventQuery;
    }

    // 캐릭터의 이벤트 목록 (보낼 시각 최신순). 숨긴 캐릭터도 지난 기록은 볼 수 있다
    @Transactional(readOnly = true)
    public List<AdminCharacterEventResponse> getEvents(Long characterId) {
        findCharacter(characterId);
        List<CharacterEvent> events = characterEventRepository.findByCharacterIdOrderBySendAtDescIdDesc(characterId);
        Map<Long, Delivery> deliveries =
                adminCharacterEventQuery.countDeliveries(events.stream().map(CharacterEvent::getId).toList());
        return events.stream()
                .map(event -> AdminCharacterEventResponse.of(event,
                        deliveries.getOrDefault(event.getId(), Delivery.NONE)))
                .toList();
    }

    @Transactional
    public AdminCharacterEventResponse create(Long characterId, AdminCharacterEventCreateRequest request) {
        checkNotHidden(findCharacter(characterId));
        Link link = link(emptyToNull(request.linkUrl()), emptyToNull(request.linkLabel()));
        checkFuture(request.sendAt());
        CharacterEvent event = characterEventRepository.save(new CharacterEvent(characterId, request.title(),
                request.body(), link.url(), link.label(), request.sendAt()));
        return AdminCharacterEventResponse.of(event, Delivery.NONE);
    }

    // 보낸 값만 바꾼다. 행을 잠그고 상태를 본다 (배치가 같은 순간 보내기 시작하는 것과 겹치지 않게)
    @Transactional
    public AdminCharacterEventResponse update(Long eventId, AdminCharacterEventUpdateRequest request) {
        CharacterEvent event = findScheduledForUpdate(eventId);
        checkNotHidden(findCharacter(event.getCharacterId()));
        // 링크: null = 그대로, 빈 문자열 = 지움. 고친 뒤의 짝을 확인한다
        String linkUrl = request.linkUrl() == null ? event.getLinkUrl() : emptyToNull(request.linkUrl());
        String linkLabel = request.linkLabel() == null ? event.getLinkLabel() : emptyToNull(request.linkLabel());
        Link link = link(linkUrl, linkLabel);
        if (request.sendAt() != null) {
            checkFuture(request.sendAt());
        }
        event.update(
                request.title() == null ? event.getTitle() : request.title(),
                request.body() == null ? event.getBody() : request.body(),
                link.url(), link.label(),
                request.sendAt() == null ? event.getSendAt() : request.sendAt());
        return AdminCharacterEventResponse.of(event, Delivery.NONE);
    }

    // 보낼 예정인 이벤트만 취소할 수 있다. 보내기 시작한 뒤에는 멈출 수 없다
    @Transactional
    public AdminCharacterEventResponse cancel(Long eventId) {
        CharacterEvent event = findScheduledForUpdate(eventId);
        event.cancel();
        return AdminCharacterEventResponse.of(event, Delivery.NONE);
    }

    private CharacterEvent findScheduledForUpdate(Long eventId) {
        CharacterEvent event = characterEventRepository.findForUpdate(eventId)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        if (!event.isScheduled()) {
            throw new BusinessException(ErrorCode.CHARACTER_EVENT_NOT_CHANGEABLE);
        }
        return event;
    }

    private Character findCharacter(Long characterId) {
        return characterRepository.findById(characterId)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    }

    // 숨긴 캐릭터(404)는 새 메시지를 만들지 않는다. 취소는 막지 않는다
    private void checkNotHidden(Character character) {
        if (character.isHidden()) {
            throw new BusinessException(ErrorCode.CHARACTER_HIDDEN, "숨긴 캐릭터의 이벤트는 등록하거나 고칠 수 없습니다.");
        }
    }

    // 지나간 시각이면 배치가 바로 보내 버리므로 막는다. 배치는 매분 확인하므로 1분 안쪽 차이는 실제로 곧 나간다
    private void checkFuture(OffsetDateTime sendAt) {
        if (!sendAt.isAfter(OffsetDateTime.now())) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "보낼 시각은 지금 이후로 입력해 주세요.");
        }
    }

    private Link link(String url, String label) {
        if ((url == null) != (label == null)) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "링크 주소와 버튼 문구는 함께 입력해 주세요.");
        }
        // 엔티티 Character와 이름이 겹쳐 java.lang.Character를 그대로 쓴다
        if (url != null && (!url.startsWith(HTTPS) || url.length() == HTTPS.length()
                || url.chars().anyMatch(java.lang.Character::isWhitespace))) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "링크 주소는 https://로 시작하는 주소를 입력해 주세요.");
        }
        return new Link(url, label);
    }

    private static String emptyToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private record Link(String url, String label) {
    }
}
