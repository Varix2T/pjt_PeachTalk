package com.peachfive.peachtalk.admin.dto;

// 관리자 응답에 넣는 회원 이메일을 가린다 (S15P31C109-366)
// ssafy@ssafy.com → s****y@s****y.com
// @ 앞부분과 도메인 이름(첫 번째 점 앞)을 각각 가리고, 그 뒤(.com, .co.kr)는 그대로 둔다
// 별표는 글자 수와 상관없이 항상 4개라 원래 길이를 알 수 없다
// 화면이 아니라 서버에서 가리는 이유: 화면에서만 가리면 응답에 원본이 남는다
public final class AdminEmailMask {

    private static final String STARS = "****";

    private AdminEmailMask() {
    }

    public static String mask(String email) {
        if (email == null) {
            return null;
        }
        int at = email.lastIndexOf('@');
        if (at < 0) {
            return maskPart(email);
        }
        String domain = email.substring(at + 1);
        int dot = domain.indexOf('.');
        String domainName = dot < 0 ? domain : domain.substring(0, dot);
        String rest = dot < 0 ? "" : domain.substring(dot);
        return maskPart(email.substring(0, at)) + "@" + maskPart(domainName) + rest;
    }

    // 3글자 이상: 첫 글자 + **** + 끝 글자
    // 2글자: 첫 글자 + **** (끝 글자까지 보이면 원본 전체가 드러난다)
    // 1글자 이하: ****
    private static String maskPart(String part) {
        if (part.length() >= 3) {
            return part.charAt(0) + STARS + part.charAt(part.length() - 1);
        }
        if (part.length() == 2) {
            return part.charAt(0) + STARS;
        }
        return STARS;
    }
}
