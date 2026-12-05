package com.peachfive.peachtalk.common.exception;

import org.springframework.http.HttpStatus;

// ErrorCode.java: 서버가 앱에 돌려줄 수 있는 오류 목록
// "code" 필드에 들어가는 에러 코드입니다
// 기능별 오류는 그 기능을 만들 때 여기에 추가해주세요

public enum ErrorCode {

    INVALID_REQUEST(HttpStatus.BAD_REQUEST, "요청 형식이 올바르지 않습니다."),
    VALIDATION_FAILED(HttpStatus.BAD_REQUEST, "입력값이 올바르지 않습니다."),
    NOT_FOUND(HttpStatus.NOT_FOUND, "요청한 대상을 찾을 수 없습니다."),
    INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "서버 내부 오류가 발생했습니다."),
    SERVICE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "잠시 후 다시 시도해 주세요."),

    // 회원·인증
    UNAUTHORIZED(HttpStatus.UNAUTHORIZED, "로그인이 필요합니다."),
    ACCESS_TOKEN_EXPIRED(HttpStatus.UNAUTHORIZED, "로그인이 만료되었습니다."),
    INVALID_CREDENTIALS(HttpStatus.UNAUTHORIZED, "이메일 또는 비밀번호가 일치하지 않습니다."),
    MEMBER_SUSPENDED(HttpStatus.FORBIDDEN, "이용 제한된 계정입니다."),
    // 로그인했지만 관리자(role = ADMIN)가 아닌 회원이 관리자 API(/api/admin/**)를 부름 (S15P31C109-329)
    ADMIN_REQUIRED(HttpStatus.FORBIDDEN, "관리자만 이용할 수 있습니다."),
    // 관리자가 상태를 바꿀 수 없는 회원: 탈퇴한 회원, 관리자 계정의 이용 제한 (S15P31C109-340). 이유는 message로 구분
    MEMBER_STATUS_NOT_CHANGEABLE(HttpStatus.CONFLICT, "이 회원의 상태는 바꿀 수 없습니다."),
    // 관리자가 등록하려는 캐릭터·그룹의 코드가 이미 쓰이고 있음 (S15P31C109-357). 무엇의 코드인지는 message로 구분
    CODE_ALREADY_EXISTS(HttpStatus.CONFLICT, "이미 사용 중인 코드입니다."),
    // 관리자가 캐릭터 갤러리 사진을 최대 장수(peachtalk.character-image.gallery-max-count)보다 많이 올리려 함 (S15P31C109-360)
    // 응답 message에는 서비스가 최대 장수를 넣는다. 예) "갤러리 사진은 최대 10장까지 등록할 수 있습니다."
    CHARACTER_IMAGE_LIMIT_EXCEEDED(HttpStatus.CONFLICT, "갤러리 사진을 더 등록할 수 없습니다."),
    // 관리자가 이미 숨긴 캐릭터를 다시 숨기거나, 숨기지 않은 캐릭터의 숨김을 풀려 함 (S15P31C109-404)
    CHARACTER_ALREADY_HIDDEN(HttpStatus.CONFLICT, "이미 숨긴 캐릭터입니다."),
    CHARACTER_NOT_HIDDEN(HttpStatus.CONFLICT, "숨긴 캐릭터가 아닙니다."),
    // 앱: 관리자가 숨긴 캐릭터와 새로 대화하려 함 (메시지 보내기·새 대화방 열기·새 음성 합성·BGM, S15P31C109-404)
    // 숨김은 해제할 수 있어 410(영구 삭제)이 아니라 409. 기존 대화 읽기는 막지 않는다
    CHARACTER_HIDDEN(HttpStatus.CONFLICT, "지금은 대화할 수 없는 캐릭터입니다."),
    // 관리자가 이미 회원이 얻은 포토카드를 지우려 함 (S15P31C109-381). 회원의 사진첩에서 카드가 사라지지 않게 막는다
    PHOTOCARD_ALREADY_OWNED(HttpStatus.CONFLICT, "이미 회원이 얻은 포토카드는 삭제할 수 없습니다."),
    // 관리자가 보내기 시작했거나(SENDING·DONE) 이미 취소된 캐릭터 이벤트 메시지를 고치거나 취소하려 함 (S15P31C109-418)
    CHARACTER_EVENT_NOT_CHANGEABLE(HttpStatus.CONFLICT, "이미 보내기 시작했거나 취소된 이벤트는 바꿀 수 없습니다."),
    INVALID_REFRESH_TOKEN(HttpStatus.UNAUTHORIZED, "다시 로그인해 주세요."),
    EMAIL_ALREADY_EXISTS(HttpStatus.CONFLICT, "이미 가입된 이메일입니다."),
    NICKNAME_ALREADY_EXISTS(HttpStatus.CONFLICT, "이미 사용 중인 닉네임입니다."),
    // 가드레일 입력 검사에서 차단된 닉네임 (가입·닉네임 수정, S15P31C109-303)
    // 가드레일의 판정 사유·공지는 앱에 보내지 않고 이 문구만 보낸다
    NICKNAME_NOT_ALLOWED(HttpStatus.BAD_REQUEST, "사용할 수 없는 닉네임이에요."),
    FILE_TOO_LARGE(HttpStatus.PAYLOAD_TOO_LARGE, "이미지 용량이 초과되었습니다."),
    INVALID_FILE_TYPE(HttpStatus.UNPROCESSABLE_CONTENT, "허용되지 않는 파일 형식입니다."),
    // 탈퇴 비밀번호 확인 실패. 401이 아닌 400: 401은 앱이 로그인 만료로 보고 로그인 화면으로 보낸다
    PASSWORD_MISMATCH(HttpStatus.BAD_REQUEST, "비밀번호가 일치하지 않습니다."),
    // 유료 구독 중인 회원이 구독 확인(confirmActiveSubscription=true) 없이 탈퇴를 요청함
    ACTIVE_SUBSCRIPTION_NOT_CONFIRMED(HttpStatus.CONFLICT, "유료 구독 중입니다. 탈퇴 전 구독 상태를 확인해 주세요."),
    // 자동 갱신 결제를 처리하는 중(READY)이라 탈퇴·즉시 해지할 수 없음. 결과가 확인되면 다시 할 수 있다 (S15P31C109-226·385)
    // 계약을 끝낸 뒤에 갱신 결제가 승인되는 일을 막는다 (탈퇴는 환불이 없고, 즉시 해지 환불은 해지한 기간만 계산한다)
    RENEWAL_PAYMENT_IN_PROGRESS(HttpStatus.CONFLICT, "구독 결제를 확인하고 있어요. 잠시 후 다시 시도해 주세요."),
    // 비밀번호 재설정 (S15P31C109-112)
    // 코드가 틀림·만료됨·이미 씀·5번 틀림·가입되지 않은 이메일을 모두 이 하나로 응답한다 (앱은 "코드 다시 받기" 안내 하나로 처리)
    INVALID_RESET_CODE(HttpStatus.BAD_REQUEST, "인증 코드가 올바르지 않거나 만료되었어요. 코드를 다시 요청해 주세요."),
    // 같은 이메일로 코드를 너무 자주 요청함 (60초에 한 번, 하루 5번). 가입 여부와 상관없이 똑같이 적용한다
    PASSWORD_RESET_TOO_MANY_REQUESTS(HttpStatus.TOO_MANY_REQUESTS, "잠시 후 다시 요청해 주세요."),

    // 채팅 (FastAPI 대화 요청)
    AI_TIMEOUT(HttpStatus.GATEWAY_TIMEOUT, "답변이 늦어지고 있어요. 잠시 후 다시 보내 주세요."),
    AI_SERVICE_ERROR(HttpStatus.BAD_GATEWAY, "답변을 만들지 못했어요. 잠시 후 다시 보내 주세요."),
    MESSAGE_BLOCKED(HttpStatus.BAD_REQUEST, "보낼 수 없는 내용이 포함되어 있어요."),
    AI_REPLY_BLOCKED(HttpStatus.BAD_GATEWAY, "답변을 만들지 못했어요. 다른 말로 다시 이야기해 주세요."),
    // 같은 대화에서 이전 메시지의 답변을 아직 만드는 중 (Redis 잠금, S15P31C109-215)
    CHAT_REPLY_IN_PROGRESS(HttpStatus.CONFLICT, "이전 메시지에 답하는 중이에요. 잠시 후 다시 보내 주세요."),
    // 배치 서버가 이 대화방에 선제발화를 만드는 중 (같은 잠금, 값이 proactive:{planId}. S15P31C109-279)
    // 캐릭터 이벤트 메시지를 넣는 중(값 event:{deliveryId}, S15P31C109-418)도 앱에는 같은 코드로 알린다
    CHAT_PROACTIVE_IN_PROGRESS(HttpStatus.CONFLICT, "캐릭터가 먼저 말을 거는 중이에요. 잠시 후 다시 보내 주세요."),

    // 결제 (토스 결제 연결부, S15P31C109-223)
    // 카드사가 결제·카드 등록을 거절함 (한도 초과, 정지 카드 등). 다른 카드로 다시 시도하면 된다
    PAYMENT_FAILED(HttpStatus.PAYMENT_REQUIRED, "결제가 승인되지 않았어요. 다른 카드로 다시 시도해 주세요."),
    // 토스 장애·시간 초과처럼 결과를 알 수 없음. 우리 쪽 설정·요청 오류도 여기로 보낸다 (서버 로그는 ERROR)
    PG_UNAVAILABLE(HttpStatus.BAD_GATEWAY, "결제 서비스에 잠시 문제가 있어요. 잠시 후 다시 시도해 주세요."),

    // 결제 주문·구독 시작 (S15P31C109-224)
    // 없거나 판매 중지된 플랜
    PLAN_NOT_FOUND(HttpStatus.NOT_FOUND, "플랜을 찾을 수 없습니다."),
    // 없는 주문. 다른 회원의 주문도 존재를 알리지 않도록 같은 응답
    ORDER_NOT_FOUND(HttpStatus.NOT_FOUND, "주문을 찾을 수 없습니다."),
    // 없는 저장 카드. 다른 회원의 카드도 같은 응답
    CARD_NOT_FOUND(HttpStatus.NOT_FOUND, "카드를 찾을 수 없습니다."),
    // 살아 있는 자동 갱신 계약이 있음 (해지 예약 포함)
    ALREADY_SUBSCRIBED(HttpStatus.CONFLICT, "이미 유료 플랜을 이용 중입니다."),

    // 저장 카드 (S15P31C109-230)
    // 살아 있는 자동 갱신 계약(ACTIVE·CANCEL_SCHEDULED)이 쓰는 카드는 지울 수 없다
    CARD_IN_USE(HttpStatus.CONFLICT, "자동 결제에 사용 중인 카드는 삭제할 수 없습니다."),

    // 구독 해지 (S15P31C109-225)
    // 살아 있는 자동 갱신 계약(ACTIVE·CANCEL_SCHEDULED)이 없음
    NO_PAID_SUBSCRIPTION(HttpStatus.CONFLICT, "이용 중인 유료 구독이 없습니다."),
    // 이미 해지 예약(CANCEL_SCHEDULED)된 계약. 해지 취소는 없다
    ALREADY_CANCELED(HttpStatus.CONFLICT, "이미 해지 예약된 구독입니다."),

    // 하루 사용량 한도 (S15P31C109-222)
    // 오늘(KST) 플랜 한도를 모두 씀. 한도 행이 없는 플랜(기능 미제공)도 같은 응답. 다음 날 0시에 다시 쓸 수 있다
    USAGE_LIMIT_EXCEEDED(HttpStatus.TOO_MANY_REQUESTS, "오늘 이용 횟수를 모두 사용했어요. 내일 다시 이용해 주세요."),

    // AI 답변 음성 (S15P31C109-315, Notion VOICE-1~3)
    // 캐릭터에 음성 ID가 없거나, 답변이 음성 합성 길이(1000자)를 넘음
    VOICE_NOT_SUPPORTED(HttpStatus.BAD_REQUEST, "이 답변은 아직 음성으로 들을 수 없어요."),
    // 지금 플랜에 음성 한도(TTS_DAILY) 행이 없음 (FREE)
    VOICE_PLAN_REQUIRED(HttpStatus.FORBIDDEN, "음성 듣기는 Pro·Max 플랜에서 이용할 수 있어요."),
    // 음성 파일을 달라고 했는데 아직 ready가 아님 (요청 전·합성 중·실패)
    VOICE_NOT_READY(HttpStatus.CONFLICT, "음성을 준비하고 있어요. 잠시 후 다시 시도해 주세요.");

    private final HttpStatus status;
    private final String message;

    ErrorCode(HttpStatus status, String message) {
        this.status = status;
        this.message = message;
    }

    public HttpStatus getStatus() {
        return status;
    }
    public String getMessage() {
        return message;
    }

}
