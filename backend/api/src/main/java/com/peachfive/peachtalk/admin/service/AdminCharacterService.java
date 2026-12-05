package com.peachfive.peachtalk.admin.service;

import com.peachfive.peachtalk.admin.dto.AdminCharacterCreateRequest;
import com.peachfive.peachtalk.admin.dto.AdminCharacterDetailResponse;
import com.peachfive.peachtalk.admin.dto.AdminCharacterGroupCreateRequest;
import com.peachfive.peachtalk.admin.dto.AdminCharacterGroupResponse;
import com.peachfive.peachtalk.admin.dto.AdminCharacterSummaryResponse;
import com.peachfive.peachtalk.admin.dto.AdminCharacterUpdateRequest;
import com.peachfive.peachtalk.admin.dto.AdminCharacterVisibility;
import com.peachfive.peachtalk.character.entity.Character;
import com.peachfive.peachtalk.character.entity.CharacterGroup;
import com.peachfive.peachtalk.character.repository.CharacterGroupRepository;
import com.peachfive.peachtalk.character.repository.CharacterRepository;
import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// 관리자 캐릭터 조회·수정(S15P31C109-339)·신규 등록과 그룹 조회·등록(357)·숨김과 숨김 해제(404)
// 관리자인지는 여기서 보지 않는다. /api/admin/** 경로에서 SecurityConfig·AdminAccessInterceptor가 먼저 막는다 (329)
@Service
public class AdminCharacterService {

    // 등록할 때 선제발화 간격을 보내지 않으면 쓰는 값. DB 컬럼 기본값(V15)과 같다
    private static final int DEFAULT_PROACTIVE_MIN_HOURS = 2;
    private static final int DEFAULT_PROACTIVE_MAX_HOURS = 6;
    private static final String INVALID_PROACTIVE_HOURS = "선제발화 최대 간격은 최소 간격보다 작을 수 없습니다.";

    private final CharacterRepository characterRepository;
    private final CharacterGroupRepository characterGroupRepository;
    private final AdminCharacterImageService adminCharacterImageService;

    public AdminCharacterService(CharacterRepository characterRepository,
                                 CharacterGroupRepository characterGroupRepository,
                                 AdminCharacterImageService adminCharacterImageService) {
        this.characterRepository = characterRepository;
        this.characterGroupRepository = characterGroupRepository;
        this.adminCharacterImageService = adminCharacterImageService;
    }

    // visibility: 공개 상태 필터 (404). VISIBLE(기본)·HIDDEN·ALL
    @Transactional(readOnly = true)
    public List<AdminCharacterSummaryResponse> getCharacters(AdminCharacterVisibility visibility) {
        // 그룹 이름은 그룹을 한 번에 읽어 붙인다 (캐릭터마다 따로 읽지 않는다)
        Map<Long, String> groupNames = characterGroupRepository.findAll().stream()
                .collect(Collectors.toMap(CharacterGroup::getId, CharacterGroup::getName));
        List<Character> characters = switch (visibility) {
            case VISIBLE -> characterRepository.findAllByHiddenAtIsNullOrderByIdAsc();
            case HIDDEN -> characterRepository.findAllByHiddenAtIsNotNullOrderByIdAsc();
            case ALL -> characterRepository.findAllByOrderByIdAsc();
        };
        return characters.stream()
                .map(character -> AdminCharacterSummaryResponse.of(character, groupNames.get(character.getGroupId())))
                .toList();
    }

    @Transactional(readOnly = true)
    public AdminCharacterDetailResponse getCharacter(Long characterId) {
        return toDetail(find(characterId));
    }

    // 보낸 값만 바꾼다. 바뀐 값은 다음 요청부터 쓰인다:
    // 앱 조회(GET /api/characters), 대화 요청의 페르소나(메인 API가 요청마다 DB에서 읽음), 배치 스캔의 N~M
    @Transactional
    public AdminCharacterDetailResponse update(Long characterId, AdminCharacterUpdateRequest request) {
        Character character = find(characterId);

        if (request.name() != null) {
            character.changeName(request.name().strip());
        }
        if (request.nameEn() != null) {
            character.changeNameEn(request.nameEn().strip());
        }
        if (request.shortBio() != null) {
            character.changeShortBio(request.shortBio().strip());
        }
        if (request.bio() != null) {
            character.changeBio(request.bio());
        }
        if (request.initialMessage() != null) {
            character.changeInitialMessage(request.initialMessage());
        }
        if (request.channelPreviewText() != null) {
            character.changeChannelPreviewText(request.channelPreviewText());
        }
        if (request.themeColor() != null) {
            character.changeThemeColor(request.themeColor());
        }
        if (request.avatarBgColor() != null) {
            character.changeAvatarBgColor(request.avatarBgColor());
        }
        if (request.personaProfile() != null) {
            character.changePersonaProfile(request.personaProfile());
        }
        if (request.voiceId() != null) {
            character.changeVoiceId(request.voiceId());
        }
        changeProactiveHours(character, request);

        // 응답의 updatedAt이 새 값이 되도록 여기서 DB에 반영한다 (@PreUpdate는 DB에 쓸 때 실행된다)
        return toDetail(characterRepository.saveAndFlush(character));
    }

    // 숨김 (404). 데이터는 지우지 않고 숨긴 시각만 남긴다
    // 숨기면 앱 목록·상세, 새 대화·음성·BGM, 선제발화 스캔·발송에서 빠진다. 기존 대화방은 회원이 계속 읽을 수 있다
    @Transactional
    public AdminCharacterDetailResponse hide(Long characterId) {
        Character character = find(characterId);
        if (character.isHidden()) {
            throw new BusinessException(ErrorCode.CHARACTER_ALREADY_HIDDEN);
        }
        character.hide();
        return toDetail(characterRepository.saveAndFlush(character));
    }

    // 숨김 해제 (404). 다시 앱 목록에 나오고, 기존 대화방에서 대화를 이어 갈 수 있다
    @Transactional
    public AdminCharacterDetailResponse unhide(Long characterId) {
        Character character = find(characterId);
        if (!character.isHidden()) {
            throw new BusinessException(ErrorCode.CHARACTER_NOT_HIDDEN);
        }
        character.unhide();
        return toDetail(characterRepository.saveAndFlush(character));
    }

    // 신규 등록 (357). 등록하면 바로 앱 캐릭터 목록(GET /api/characters)에 나오고 대화방을 열 수 있다
    // 삭제 기능은 없다. 앱에서 내리려면 숨긴다(404)
    @Transactional
    public AdminCharacterDetailResponse create(AdminCharacterCreateRequest request) {
        CharacterGroup group = characterGroupRepository.findById(request.groupId())
                .orElseThrow(() -> new BusinessException(ErrorCode.VALIDATION_FAILED, "소속 그룹을 찾을 수 없습니다."));
        if (characterRepository.existsByCode(request.code())) {
            throw new BusinessException(ErrorCode.CODE_ALREADY_EXISTS, "이미 사용 중인 캐릭터 코드입니다.");
        }
        int minHours = request.proactiveMinHours() != null
                ? request.proactiveMinHours() : DEFAULT_PROACTIVE_MIN_HOURS;
        int maxHours = request.proactiveMaxHours() != null
                ? request.proactiveMaxHours() : DEFAULT_PROACTIVE_MAX_HOURS;
        if (maxHours < minHours) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, INVALID_PROACTIVE_HOURS);
        }

        Character character = characterRepository.saveAndFlush(Character.create(
                group.getId(),
                request.code(),
                request.name().strip(),
                request.nameEn().strip(),
                request.shortBio().strip(),
                request.bio(),
                request.initialMessage(),
                request.channelPreviewText(),
                request.themeColor(),
                request.avatarBgColor(),
                request.personaProfile(),
                request.voiceId(),
                minHours,
                maxHours));
        return AdminCharacterDetailResponse.of(character, group, adminCharacterImageService.getImages(character.getId()));
    }

    @Transactional(readOnly = true)
    public List<AdminCharacterGroupResponse> getGroups() {
        return characterGroupRepository.findAllByOrderByIdAsc().stream()
                .map(AdminCharacterGroupResponse::from)
                .toList();
    }

    // 그룹 등록 (357). 다른 IP의 캐릭터를 넣기 전에 그 IP의 그룹을 만든다
    // 그룹 배경(context)은 그 그룹 캐릭터의 대화 요청마다 페르소나 앞에 붙는다
    @Transactional
    public AdminCharacterGroupResponse createGroup(AdminCharacterGroupCreateRequest request) {
        if (characterGroupRepository.existsByCode(request.code())) {
            throw new BusinessException(ErrorCode.CODE_ALREADY_EXISTS, "이미 사용 중인 그룹 코드입니다.");
        }
        CharacterGroup group = characterGroupRepository.saveAndFlush(
                new CharacterGroup(request.code(), request.name().strip(), request.context()));
        return AdminCharacterGroupResponse.from(group);
    }

    // 최소·최대 중 하나만 보내도 저장된 나머지 값과 합쳐 "최대 >= 최소"를 확인한다
    // DB 제약(ck_characters_proactive_hours)도 막지만, 그 전에 400과 이유를 돌려준다
    private void changeProactiveHours(Character character, AdminCharacterUpdateRequest request) {
        if (request.proactiveMinHours() == null && request.proactiveMaxHours() == null) {
            return;
        }
        int minHours = request.proactiveMinHours() != null
                ? request.proactiveMinHours() : character.getProactiveMinHours();
        int maxHours = request.proactiveMaxHours() != null
                ? request.proactiveMaxHours() : character.getProactiveMaxHours();
        if (maxHours < minHours) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, INVALID_PROACTIVE_HOURS);
        }
        character.changeProactiveHours(minHours, maxHours);
    }

    // 사진(360)은 AdminCharacterImageService가 읽는다 (같은 트랜잭션에 참여)
    private AdminCharacterDetailResponse toDetail(Character character) {
        return AdminCharacterDetailResponse.of(character,
                characterGroupRepository.findById(character.getGroupId()).orElse(null),
                adminCharacterImageService.getImages(character.getId()));
    }

    private Character find(Long characterId) {
        return characterRepository.findById(characterId)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    }
}
