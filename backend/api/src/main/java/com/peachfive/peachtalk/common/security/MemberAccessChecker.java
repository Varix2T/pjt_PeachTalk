package com.peachfive.peachtalk.common.security;

/**
 * 로그인한 회원이 지금 서비스를 쓸 수 있는지 확인한다.
 * Access Token은 만료까지(최대 30분) 유효하므로, 그 사이 탈퇴·이용 제한된 회원을 기능마다 여기서 막는다.
 * - 없음·탈퇴: 401 UNAUTHORIZED (앱이 로그인 화면으로 보낸다)
 * - 이용 제한: 403 MEMBER_SUSPENDED
 *
 * 구현은 회원 기능(user)이 맡는다. 다른 기능(subscription, chat 등)은 이 인터페이스만 알면 되므로
 * user → subscription 한 방향 의존을 유지한 채 같은 기준으로 막을 수 있다.
 */
public interface MemberAccessChecker {

    void checkUsable(Long memberId);

    // checkUsable과 같은 기준으로 판단하되 예외 대신 결과만 돌려준다 (없음·탈퇴·이용 제한이면 false)
    // 요청한 회원이 없는 곳(자동 갱신 스케줄러 등)에서 "이 회원에게 계속 서비스할지"를 정할 때 쓴다
    boolean isUsable(Long memberId);

    // 관리자 API를 쓸 수 있는지 확인한다 (S15P31C109-329). checkUsable 기준을 먼저 적용하고, DB의 role이 ADMIN인지 본다
    // - 없음·탈퇴: 401 UNAUTHORIZED / 이용 제한: 403 MEMBER_SUSPENDED / 관리자 아님: 403 ADMIN_REQUIRED
    // 토큰의 역할은 Access 만료(최대 30분)까지 남으므로, 권한을 회수하면 바로 막히도록 요청마다 DB를 다시 본다
    void checkAdmin(Long memberId);
}
