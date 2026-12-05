package com.peachfive.peachtalk.common.storage;

// 검사를 통과한 이미지 파일. ImageFileValidator만 만든다
// 예외: 가짜 음성 합성(FakeAiTtsClient)이 무음 WAV를 저장소에 올릴 때도 쓴다 (S15P31C109-315)
// contentType·extension은 앱이 보낸 값이 아니라 파일 내용(첫 바이트)으로 판단한 값이다
public record ImageFile(byte[] content, String contentType, String extension) {

    public long size() {
        return content.length;
    }
}
