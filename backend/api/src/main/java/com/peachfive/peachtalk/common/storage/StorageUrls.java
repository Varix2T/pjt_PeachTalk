package com.peachfive.peachtalk.common.storage;

// 저장소 키를 앱에 내보낼 주소로 바꾼다. 가짜·S3 구현체가 같은 규칙을 쓴다
final class StorageUrls {

    private StorageUrls() {
    }

    // "http://localhost:8080/api/images/" + "members/1/profile-ab.jpg" → "http://localhost:8080/api/images/members/1/profile-ab.jpg"
    static String join(String baseUrl, String key) {
        if (key == null) {
            return null;
        }
        String base = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        return base + "/" + key;
    }
}
