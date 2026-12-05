package com.peachfive.peachtalk.user.entity;

/** 회원 상태. DB의 members.status 값과 이름이 같다 */
public enum MemberStatus {
    ACTIVE,      // 정상
    SUSPENDED,   // 이용 제한
    WITHDRAWN    // 탈퇴
}
