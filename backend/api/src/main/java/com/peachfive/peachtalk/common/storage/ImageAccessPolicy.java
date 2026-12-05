package com.peachfive.peachtalk.common.storage;

/**
 * 비공개 이미지를 누가 볼 수 있는지 정하는 규칙. 이미지 조회 API(GET /api/images/{key}, S15P31C109-207)가 쓴다.
 * 저장 경로(키 앞부분)마다 구현체 하나를 둔다. 예) members/ → 회원 본인만 (user의 MemberImageAccessPolicy)
 *
 * 조회 API는 키를 맡는 규칙을 찾아 canRead를 묻기만 한다. 맡는 규칙이 없는 경로는 모두 404로 막는다(기본 거부).
 * 새 비공개 이미지를 추가할 때는 S3 권한(인프라) + 이 인터페이스의 구현체 + DB에 키 저장만 하면 되고 조회 API는 바꾸지 않는다.
 * 구현은 각 기능이 맡는다 (MemberAccessChecker처럼 common은 인터페이스만 안다).
 */
public interface ImageAccessPolicy {

    // 이 규칙이 맡는 키인지 (보통 경로 앞부분으로 판단)
    boolean supports(String key);

    // 로그인한 회원이 이 키의 이미지를 볼 수 있는지. supports가 true인 키만 들어온다
    boolean canRead(Long memberId, String key);
}
