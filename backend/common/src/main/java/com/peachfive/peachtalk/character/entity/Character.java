package com.peachfive.peachtalk.character.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;

/**
 * characters 테이블 (V4__create_chat_tables.sql, 공개 필드는 V5에서 추가).
 * 캐릭터 이름·페르소나는 코드에 두지 않고 이 테이블에서 관리한다.
 * personaProfile·personaVersion은 FastAPI 대화 요청에만 쓰고 앱 응답에는 내보내지 않는다. voiceId도 앱에 내보내지 않는다.
 * 값은 관리자 API(/api/admin/characters, S15P31C109-339)로 고친다. code·groupId는 고치지 않는다.
 */
@Entity
@Table(name = "characters")
public class Character {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "group_id", nullable = false)
    private Long groupId; // 소속 그룹(character_groups). 연관관계 매핑 없이 ID만 둔다

    @Column(name = "code", nullable = false, length = 50, unique = true)
    private String code;

    @Column(name = "name", nullable = false, length = 100)
    private String name;

    @Column(name = "name_en", nullable = false, length = 100)
    private String nameEn;

    @Column(name = "short_bio", nullable = false, length = 200)
    private String shortBio;

    @Column(name = "bio", nullable = false, columnDefinition = "text")
    private String bio;

    @Column(name = "initial_message", nullable = false, columnDefinition = "text")
    private String initialMessage;

    @Column(name = "channel_preview_text", length = 100)
    private String channelPreviewText;

    @Column(name = "theme_color", nullable = false, length = 7)
    private String themeColor;

    @Column(name = "avatar_bg_color", nullable = false, length = 7)
    private String avatarBgColor;

    @Column(name = "profile_image_url", length = 500)
    private String profileImageUrl;

    @Column(name = "persona_profile", nullable = false, columnDefinition = "text")
    private String personaProfile;

    @Column(name = "persona_version", nullable = false)
    private Integer personaVersion;

    // 음성 ID (V17, S15P31C109-314). FastAPI POST /tts에 그대로 넘긴다. null이면 음성 미지원 캐릭터
    @Column(name = "voice_id", length = 50)
    private String voiceId;

    @Column(name = "bgm_storage_key", length = 512)
    private String bgmStorageKey;

    // 선제발화 간격 N~M시간 (V15, S15P31C109-278). 배치 스캔은 SQL로 직접 읽고, 값은 관리자 API가 바꾼다 (339)
    // DB 제약 ck_characters_proactive_hours: min >= 1, max >= min
    @Column(name = "proactive_min_hours", nullable = false)
    private Integer proactiveMinHours;

    @Column(name = "proactive_max_hours", nullable = false)
    private Integer proactiveMaxHours;

    // 숨긴 시각 (V23, S15P31C109-404). null이면 공개. 숨겨도 데이터는 지우지 않는다
    // 숨기면 앱 목록·상세, 새 대화·음성·BGM, 선제발화 스캔·발송에서 빠지고, 기존 대화방은 읽기만 된다
    @Column(name = "hidden_at")
    private OffsetDateTime hiddenAt;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;

    protected Character() {
        // JPA가 사용하는 기본 생성자
    }

    // 관리자 신규 등록 (S15P31C109-357). 형식·중복·그룹 존재 검사는 호출하는 쪽(AdminCharacterService)이 먼저 한다
    // code·groupId는 등록 뒤 바꾸지 않는다. 페르소나 버전은 1에서 시작하고, 프로필 이미지는 없는 상태로 만든다
    public static Character create(Long groupId, String code, String name, String nameEn, String shortBio, String bio,
                                   String initialMessage, String channelPreviewText, String themeColor,
                                   String avatarBgColor, String personaProfile, String voiceId,
                                   int proactiveMinHours, int proactiveMaxHours) {
        Character character = new Character();
        character.groupId = groupId;
        character.code = code;
        character.name = name;
        character.nameEn = nameEn;
        character.shortBio = shortBio;
        character.bio = bio;
        character.initialMessage = initialMessage;
        character.channelPreviewText = blankToNull(channelPreviewText);
        character.themeColor = themeColor;
        character.avatarBgColor = avatarBgColor;
        character.personaProfile = personaProfile;
        character.personaVersion = 1;
        character.voiceId = blankToNull(voiceId);
        character.proactiveMinHours = proactiveMinHours;
        character.proactiveMaxHours = proactiveMaxHours;
        character.createdAt = OffsetDateTime.now();
        character.updatedAt = character.createdAt;
        return character;
    }

    // DB에 updated_at 자동 갱신 장치가 없어서 수정될 때마다 직접 바꾼다 (Member와 같은 방식)
    @PreUpdate
    void touchUpdatedAt() {
        this.updatedAt = OffsetDateTime.now();
    }

    // ===== 관리자 수정 (S15P31C109-339) =====
    // 형식·길이·범위 검사는 호출하는 쪽(AdminCharacterService)이 먼저 한다

    public void changeName(String name) {
        this.name = name;
    }

    public void changeNameEn(String nameEn) {
        this.nameEn = nameEn;
    }

    public void changeShortBio(String shortBio) {
        this.shortBio = shortBio;
    }

    public void changeBio(String bio) {
        this.bio = bio;
    }

    // 새로 만들어지는 대화방부터 적용된다. 이미 있는 대화방의 첫 인사는 바뀌지 않는다
    public void changeInitialMessage(String initialMessage) {
        this.initialMessage = initialMessage;
    }

    // 빈 문자열·공백이면 지운다 (NULL이면 앱이 기본 문구를 보여 준다)
    public void changeChannelPreviewText(String channelPreviewText) {
        this.channelPreviewText = blankToNull(channelPreviewText);
    }

    public void changeThemeColor(String themeColor) {
        this.themeColor = themeColor;
    }

    public void changeAvatarBgColor(String avatarBgColor) {
        this.avatarBgColor = avatarBgColor;
    }

    // 내용이 실제로 바뀔 때만 버전을 1 올린다
    // 수정 화면은 폼 전체를 보내므로 같은 본문이 다시 와도 버전이 오르면 안 된다
    public void changePersonaProfile(String personaProfile) {
        if (personaProfile.equals(this.personaProfile)) {
            return;
        }
        this.personaProfile = personaProfile;
        this.personaVersion = this.personaVersion + 1;
    }

    // 빈 문자열·공백이면 지운다 (NULL이면 음성 미지원. DB 제약 ck_characters_voice_id가 빈 문자열을 막는다)
    public void changeVoiceId(String voiceId) {
        this.voiceId = blankToNull(voiceId);
    }

    public void changeProactiveHours(int minHours, int maxHours) {
        this.proactiveMinHours = minHours;
        this.proactiveMaxHours = maxHours;
    }

    // ===== 숨김 (S15P31C109-404) =====
    // 이미 숨겼는지·숨기지 않았는지 검사는 호출하는 쪽(AdminCharacterService)이 먼저 한다 (409로 거절)

    public void hide() {
        this.hiddenAt = OffsetDateTime.now();
    }

    public void unhide() {
        this.hiddenAt = null;
    }

    public boolean isHidden() {
        return hiddenAt != null;
    }

    private static String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.strip();
    }

    public Long getId() {
        return id;
    }

    public Long getGroupId() {
        return groupId;
    }

    public String getCode() {
        return code;
    }

    public String getName() {
        return name;
    }

    public String getNameEn() {
        return nameEn;
    }

    public String getShortBio() {
        return shortBio;
    }

    public String getBio() {
        return bio;
    }

    public String getInitialMessage() {
        return initialMessage;
    }

    public String getChannelPreviewText() {
        return channelPreviewText;
    }

    public String getThemeColor() {
        return themeColor;
    }

    public String getAvatarBgColor() {
        return avatarBgColor;
    }

    public String getProfileImageUrl() {
        return profileImageUrl;
    }

    public String getPersonaProfile() {
        return personaProfile;
    }

    public Integer getPersonaVersion() {
        return personaVersion;
    }

    public String getBgmStorageKey() {
        return bgmStorageKey;
    }

    public boolean hasBgm() {
        return bgmStorageKey != null && !bgmStorageKey.isBlank();
    }

    public String getVoiceId() {
        return voiceId;
    }

    public Integer getProactiveMinHours() {
        return proactiveMinHours;
    }

    public Integer getProactiveMaxHours() {
        return proactiveMaxHours;
    }

    public OffsetDateTime getHiddenAt() {
        return hiddenAt;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }

    public OffsetDateTime getUpdatedAt() {
        return updatedAt;
    }
}
