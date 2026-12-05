package com.peachfive.peachtalk.user.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;

/**
 * members 테이블 (V1__create_member_tables.sql).
 * 이메일·닉네임 중복은 탈퇴하지 않은 회원끼리만 금지한다 (부분 UNIQUE 인덱스).
 */
@Entity
@Table(name = "members")
public class Member {

    // DB 부분 UNIQUE 인덱스 이름. 동시에 같은 이메일·닉네임으로 저장하다 걸린 경우를 409로 바꿀 때 쓴다
    public static final String EMAIL_UNIQUE_INDEX = "ux_members_email_active";
    public static final String NICKNAME_UNIQUE_INDEX = "ux_members_nickname_active";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "email", nullable = false, length = 100)
    private String email;

    @Column(name = "password_hash", nullable = false, length = 100)
    private String passwordHash;

    @Column(name = "nickname", nullable = false, length = 12)
    private String nickname;

    @Column(name = "birthday", nullable = false)
    private LocalDate birthday;

    @Column(name = "status_message", length = 60)
    private String statusMessage;

    @Column(name = "profile_image_key", length = 512)
    private String profileImageKey;

    @Column(name = "background_image_key", length = 512)
    private String backgroundImageKey;

    @Enumerated(EnumType.STRING)
    @Column(name = "role", nullable = false, length = 20)
    private MemberRole role;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private MemberStatus status;

    @Column(name = "withdrawn_at")
    private OffsetDateTime withdrawnAt;

    @Column(name = "withdrawal_reason", length = 200)
    private String withdrawalReason;

    // 알림 설정 (S15P31C109-280). 둘 다 기본 켜짐
    // push_enabled(V16): "새 메시지 수신 알림". 끄면 선제발화 메시지는 저장되지만 푸시만 보내지 않는다
    @Column(name = "push_enabled", nullable = false)
    private boolean pushEnabled;

    // proactive_enabled(V15): "캐릭터 선제 발화 알림". 끄면 배치 스캔에서 빠져 선제발화 메시지 자체를 만들지 않는다
    @Column(name = "proactive_enabled", nullable = false)
    private boolean proactiveEnabled;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;

    protected Member() {
        // JPA가 사용하는 기본 생성자
    }

    // 회원가입. 비밀번호는 BCrypt로 바꾼 값만 받는다
    public Member(String email, String passwordHash, String nickname,
                  LocalDate birthday, String statusMessage) {
        this.email = email;
        this.passwordHash = passwordHash;
        this.nickname = nickname;
        this.birthday = birthday;
        this.statusMessage = blankToNull(statusMessage);
        this.role = MemberRole.MEMBER;
        this.status = MemberStatus.ACTIVE;
        this.pushEnabled = true;
        this.proactiveEnabled = true;
        this.createdAt = OffsetDateTime.now();
        this.updatedAt = this.createdAt;
    }

    // DB에 updated_at 자동 갱신 장치가 없어서 수정될 때마다 직접 바꾼다
    @PreUpdate
    void touchUpdatedAt() {
        this.updatedAt = OffsetDateTime.now();
    }

    // 내 정보 수정. 형식·중복 검사는 호출하는 쪽(MemberService)이 먼저 한다
    public void changeNickname(String nickname) {
        this.nickname = nickname;
    }

    // 빈 문자열·공백이면 상태 메시지를 지운다
    public void changeStatusMessage(String statusMessage) {
        this.statusMessage = blankToNull(statusMessage);
    }

    // 이미지 키(저장소 경로). null이면 이미지 없음 → 앱이 기본 이미지를 보여 준다
    public String getImageKey(MemberImageType type) {
        return switch (type) {
            case PROFILE -> profileImageKey;
            case BACKGROUND -> backgroundImageKey;
        };
    }

    public void changeImageKey(MemberImageType type, String key) {
        switch (type) {
            case PROFILE -> this.profileImageKey = key;
            case BACKGROUND -> this.backgroundImageKey = key;
        }
    }

    // 회원 탈퇴. 행은 지우지 않고 상태만 바꾼다 (이력 보관, 파기는 withdrawn_at 기준으로 나중에)
    // 이용 제한 회원도 탈퇴할 수 있다. 사유는 선택이며 빈 문자열·공백이면 저장하지 않는다
    // 비밀번호·구독 확인과 이미지·토큰 정리는 호출하는 쪽(MemberService)이 맡는다
    // DB 제약: WITHDRAWN ⇔ withdrawn_at 있음 (ck_members_withdrawn), 사유는 WITHDRAWN일 때만 (ck_members_withdrawal_reason)
    public void withdraw(String reason) {
        if (isWithdrawn()) {
            // 서비스가 탈퇴 회원을 먼저 401로 걸러 내므로 여기까지 오면 코드 오류다
            throw new IllegalStateException("이미 탈퇴한 회원입니다. memberId=" + id);
        }
        this.status = MemberStatus.WITHDRAWN;
        // DB(TIMESTAMPTZ)는 마이크로초까지만 저장한다. 메모리 값도 맞춰서 AI 알림 시각과 DB 값이 같게 한다
        this.withdrawnAt = OffsetDateTime.now().truncatedTo(ChronoUnit.MICROS);
        this.withdrawalReason = blankToNull(reason);
    }

    // 비밀번호 변경 (비밀번호 재설정 S15P31C109-112). 해시는 호출하는 쪽(api)이 만든다
    // 본인 확인(인증 코드)과 토큰 정리는 호출하는 쪽(PasswordResetService)이 맡는다
    public void changePassword(String passwordHash) {
        this.passwordHash = passwordHash;
    }

    // 알림 설정 수정. null인 값은 바꾸지 않는다 (PATCH)
    public void changeNotificationSettings(Boolean pushEnabled, Boolean proactiveEnabled) {
        if (pushEnabled != null) {
            this.pushEnabled = pushEnabled;
        }
        if (proactiveEnabled != null) {
            this.proactiveEnabled = proactiveEnabled;
        }
    }

    // 관리자의 이용 제한·해제 (S15P31C109-340). 탈퇴 회원은 상태를 바꿀 수 없다
    // 누구를 제한할 수 있는지(관리자 계정 제외 등)는 호출하는 쪽(AdminMemberService)이 먼저 확인한다
    // 제한하면 로그인이 막히고(AuthService), 이미 받은 토큰도 기능마다 403으로 막힌다(MemberAccessChecker)
    public void suspend() {
        requireNotWithdrawn();
        this.status = MemberStatus.SUSPENDED;
    }

    public void liftSuspension() {
        requireNotWithdrawn();
        this.status = MemberStatus.ACTIVE;
    }

    private void requireNotWithdrawn() {
        if (isWithdrawn()) {
            // 서비스가 탈퇴 회원을 먼저 409로 걸러 내므로 여기까지 오면 코드 오류다
            throw new IllegalStateException("탈퇴한 회원의 상태는 바꿀 수 없습니다. memberId=" + id);
        }
    }

    public boolean isSuspended() {
        return status == MemberStatus.SUSPENDED;
    }

    public boolean isWithdrawn() {
        return status == MemberStatus.WITHDRAWN;
    }

    // 빈 문자열·공백은 NULL로 저장 (DB 제약 ck_members_status_message)
    private static String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.strip();
    }

    public Long getId() { return id; }
    public String getEmail() { return email; }
    public String getPasswordHash() { return passwordHash; }
    public String getNickname() { return nickname; }
    public LocalDate getBirthday() { return birthday; }
    public String getStatusMessage() { return statusMessage; }
    public String getProfileImageKey() { return profileImageKey; }
    public String getBackgroundImageKey() { return backgroundImageKey; }
    public MemberRole getRole() { return role; }
    public MemberStatus getStatus() { return status; }
    public OffsetDateTime getWithdrawnAt() { return withdrawnAt; }
    public String getWithdrawalReason() { return withdrawalReason; }
    public boolean isPushEnabled() { return pushEnabled; }
    public boolean isProactiveEnabled() { return proactiveEnabled; }
    public OffsetDateTime getCreatedAt() { return createdAt; }
    public OffsetDateTime getUpdatedAt() { return updatedAt; }
}
