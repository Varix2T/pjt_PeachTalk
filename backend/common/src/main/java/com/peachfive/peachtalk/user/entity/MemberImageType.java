package com.peachfive.peachtalk.user.entity;

import java.util.UUID;

// 회원 이미지 종류와 저장소 키 규칙
// 키: members/{memberId}/{종류}-{임의값}.{확장자}  예) members/101/profile-7f3a9c2e.jpg
// 바꿀 때마다 새 키를 만든다 → 앱·CDN이 옛 이미지를 캐시해 둬도 새 주소라 바로 바뀌고,
// 새 파일 저장이 실패해도 기존 파일은 그대로 남는다
public enum MemberImageType {

    PROFILE("profile"),
    BACKGROUND("background");

    private final String keyName;

    MemberImageType(String keyName) {
        this.keyName = keyName;
    }

    public String newKey(Long memberId, String extension) {
        String random = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        return "members/" + memberId + "/" + keyName + "-" + random + "." + extension;
    }
}
