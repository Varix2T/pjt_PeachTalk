package com.peachfive.peachtalk.common.storage;

import java.io.InputStream;

// 저장소에서 읽은 이미지. 비공개 버킷이라 Spring이 읽어서 앱에 그대로 전달한다 (S15P31C109-207)
// content는 다 쓰고 나면 닫아야 한다 (S3는 연결을 붙잡고 있다)
// contentType·contentLength는 업로드할 때 저장한 값이다. S3가 값을 주지 않으면 각각 기본 형식·-1
public record StoredImage(InputStream content, String contentType, long contentLength) {

    static final String DEFAULT_CONTENT_TYPE = "application/octet-stream";
}
