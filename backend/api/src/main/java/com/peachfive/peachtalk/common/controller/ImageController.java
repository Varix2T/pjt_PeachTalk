package com.peachfive.peachtalk.common.controller;

import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.common.security.LoginMember;
import com.peachfive.peachtalk.common.security.MemberAccessChecker;
import com.peachfive.peachtalk.common.storage.ImageAccessPolicy;
import com.peachfive.peachtalk.common.storage.ImageStorage;
import com.peachfive.peachtalk.common.storage.StoredImage;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * COMMON-1 비공개 이미지 조회 (GET /api/images/{key}, S15P31C109-207).
 * S3 버킷이 비공개라 앱이 S3에서 직접 받을 수 없다. 로그인 회원이 볼 수 있는 이미지인지 확인한 뒤 저장소에서 읽어 그대로 전달한다.
 * 앱은 주소를 직접 만들지 않고 다른 API가 준 이미지 주소(ImageStorage.toUrl = STORAGE_BASE_URL + 키)를 Authorization 헤더와 함께 부른다.
 *
 * 처리 순서: 키 형식 → 쓸 수 있는 회원인지 → 키를 맡는 규칙(ImageAccessPolicy)의 허용 → 저장소에서 읽기
 * 볼 수 없는 이미지는 이유와 상관없이 404 (남의 이미지가 있는지조차 알려 주지 않는다)
 */
@RestController
public class ImageController {

    // 키: 소문자 경로 이름 + "/"로 나뉜 구간들. 예) members/101/profile-7f3a9c2e.jpg
    private static final Pattern KEY_PATTERN = Pattern.compile("^[a-z0-9-]+(/[A-Za-z0-9._-]+)+$");
    private static final int MAX_KEY_LENGTH = 500;

    // 키가 바뀔 때마다 주소도 바뀌므로 같은 주소의 내용은 그대로다 → 기기에 오래 캐시해도 된다. 공유 캐시에는 남기지 않는다
    private static final String CACHE_CONTROL = "private, max-age=31536000, immutable";

    private final ImageStorage imageStorage;
    private final List<ImageAccessPolicy> accessPolicies;
    private final MemberAccessChecker memberAccessChecker;

    public ImageController(ImageStorage imageStorage,
                           List<ImageAccessPolicy> accessPolicies,
                           MemberAccessChecker memberAccessChecker) {
        this.imageStorage = imageStorage;
        this.accessPolicies = accessPolicies;
        this.memberAccessChecker = memberAccessChecker;
    }

    // {*key}는 "/"를 포함한 나머지 경로 전체를 받는다 (앞에 "/"가 붙어 온다)
    @GetMapping("/images/{*key}")
    public ResponseEntity<InputStreamResource> getImage(@AuthenticationPrincipal LoginMember loginMember,
                                                        @PathVariable String key) {
        Long memberId = loginMember.memberId();
        // 탈퇴·없는 회원 401, 이용 제한 403 (다른 회원 API와 같은 기준)
        memberAccessChecker.checkUsable(memberId);

        String imageKey = key.startsWith("/") ? key.substring(1) : key;
        if (!isValidKey(imageKey) || !canRead(memberId, imageKey)) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }

        StoredImage image = imageStorage.read(imageKey)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));

        ResponseEntity.BodyBuilder response = ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(image.contentType()))
                .header(HttpHeaders.CACHE_CONTROL, CACHE_CONTROL);
        if (image.contentLength() >= 0) {
            response.contentLength(image.contentLength());
        }
        // 다 보내면 스트림은 Spring이 닫는다
        return response.body(new InputStreamResource(image.content()));
    }

    // ".."(상위 경로)·빈 구간·허용하지 않는 문자·너무 긴 키는 저장소에 묻기 전에 거른다
    private static boolean isValidKey(String key) {
        return key.length() <= MAX_KEY_LENGTH
                && !key.contains("..")
                && KEY_PATTERN.matcher(key).matches();
    }

    // 키를 맡는 규칙이 없으면 거부 (새 비공개 이미지는 규칙 구현체를 추가해야 열린다)
    private boolean canRead(Long memberId, String key) {
        return accessPolicies.stream()
                .filter(policy -> policy.supports(key))
                .findFirst()
                .map(policy -> policy.canRead(memberId, key))
                .orElse(false);
    }
}
