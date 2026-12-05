package com.peachfive.peachtalk.voice.controller;

import com.peachfive.peachtalk.common.security.LoginMember;
import com.peachfive.peachtalk.common.security.MemberAccessChecker;
import com.peachfive.peachtalk.common.storage.StoredImage;
import com.peachfive.peachtalk.voice.dto.VoiceStateResponse;
import com.peachfive.peachtalk.voice.service.VoiceService;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * AI 답변 음성 (S15P31C109-315, Notion voice | 음성).
 * VOICE-1 POST /api/chats/{characterId}/messages/{messageId}/voice        음성 요청 (ready 200 / generating 202)
 * VOICE-2 GET  /api/chats/{characterId}/messages/{messageId}/voice        상태 조회 (폴링용, 합성을 시작하지 않음)
 * VOICE-3 GET  /api/chats/{characterId}/messages/{messageId}/voice/audio  음성 파일 (audio/wav)
 *
 * 세 API 모두 로그인 필요. 탈퇴·없는 회원 401, 이용 제한 403 (다른 회원 API와 같은 기준) 뒤에 VoiceService의 확인 순서를 따른다
 */
@RestController
@RequestMapping("/chats/{characterId}/messages/{messageId}/voice")
public class VoiceController {

    private static final MediaType AUDIO_WAV = MediaType.parseMediaType("audio/wav");
    // 같은 답변은 한 번만 합성하고 다시 합성해도 같은 키에 덮어쓴다 → 기기에 하루만 캐시한다. 공유 캐시에는 남기지 않는다
    private static final String CACHE_CONTROL = "private, max-age=86400";

    private final VoiceService voiceService;
    private final MemberAccessChecker memberAccessChecker;

    public VoiceController(VoiceService voiceService, MemberAccessChecker memberAccessChecker) {
        this.voiceService = voiceService;
        this.memberAccessChecker = memberAccessChecker;
    }

    // VOICE-1. 이미 만든 음성이면 200 ready, 합성을 시작했거나 합성 중이면 202 generating
    @PostMapping
    public ResponseEntity<VoiceStateResponse> requestVoice(@AuthenticationPrincipal LoginMember loginMember,
                                                           @PathVariable Long characterId,
                                                           @PathVariable Long messageId) {
        VoiceStateResponse response = voiceService.requestVoice(usableMemberId(loginMember), characterId, messageId);
        HttpStatus status = VoiceStateResponse.READY.equals(response.voiceState()) ? HttpStatus.OK : HttpStatus.ACCEPTED;
        return ResponseEntity.status(status).body(response);
    }

    // VOICE-2
    @GetMapping
    public VoiceStateResponse getVoice(@AuthenticationPrincipal LoginMember loginMember,
                                       @PathVariable Long characterId,
                                       @PathVariable Long messageId) {
        return voiceService.getVoice(usableMemberId(loginMember), characterId, messageId);
    }

    // VOICE-3. 본문은 JSON이 아니라 WAV 바이너리
    @GetMapping("/audio")
    public ResponseEntity<InputStreamResource> getAudio(@AuthenticationPrincipal LoginMember loginMember,
                                                        @PathVariable Long characterId,
                                                        @PathVariable Long messageId) {
        StoredImage audio = voiceService.getAudio(usableMemberId(loginMember), characterId, messageId);
        ResponseEntity.BodyBuilder response = ResponseEntity.ok()
                .contentType(AUDIO_WAV)
                .header(HttpHeaders.CACHE_CONTROL, CACHE_CONTROL);
        if (audio.contentLength() >= 0) {
            response.contentLength(audio.contentLength());
        }
        // 다 보내면 스트림은 Spring이 닫는다
        return response.body(new InputStreamResource(audio.content()));
    }

    private Long usableMemberId(LoginMember loginMember) {
        Long memberId = loginMember.memberId();
        memberAccessChecker.checkUsable(memberId);
        return memberId;
    }
}
