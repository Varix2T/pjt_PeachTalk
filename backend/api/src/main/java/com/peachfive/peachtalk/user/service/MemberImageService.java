package com.peachfive.peachtalk.user.service;

import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.common.storage.ImageFile;
import com.peachfive.peachtalk.common.storage.ImageFileValidator;
import com.peachfive.peachtalk.common.storage.ImageStorage;
import com.peachfive.peachtalk.user.dto.MemberResponse;
import com.peachfive.peachtalk.user.dto.MemberSummaryResponse;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.entity.MemberImageType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

// 회원 프로필·배경 이미지 교체·삭제. 회원가입·내 정보 수정이 같이 쓴다
// DB(키)와 저장소(파일)가 따로라서, DB 저장 결과에 맞춰 파일을 정리한다
//  - 교체: 새 파일 업로드 → 키 변경 → DB 저장 성공 후 옛 파일 삭제
//  - DB 저장이 실패(롤백)하면 방금 올린 새 파일을 지운다 → 주인 없는 파일이 남지 않는다
//  - 옛 파일 삭제가 실패해도 DB는 이미 새 키라서 회원에게 영향이 없다 (로그만 남긴다)
@Service
public class MemberImageService {

    private static final Logger log = LoggerFactory.getLogger(MemberImageService.class);

    private final ImageStorage imageStorage;

    public MemberImageService(ImageStorage imageStorage) {
        this.imageStorage = imageStorage;
    }

    // 업로드 전에 모든 파일을 먼저 검사한다. 파트가 없거나 빈 파일이면 null (보내지 않은 것으로 본다)
    public ImageFile validate(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            return null;
        }
        return ImageFileValidator.validate(file);
    }

    // 새 파일과 삭제 요청이 함께 오면 무엇을 원하는지 알 수 없어 앱 오류로 보고 거부한다
    public void checkNotConflicting(ImageFile newImage, boolean remove, MemberImageType type) {
        if (newImage != null && remove) {
            String name = type == MemberImageType.PROFILE ? "프로필" : "배경";
            throw new BusinessException(ErrorCode.VALIDATION_FAILED,
                    name + " 사진 변경과 삭제를 함께 요청할 수 없습니다.");
        }
    }

    // 트랜잭션 안에서 호출해야 한다 (DB 저장 결과에 맞춰 파일을 정리하므로)
    // newImage가 있으면 교체, remove면 삭제, 둘 다 아니면 아무것도 하지 않는다
    public void apply(Member member, MemberImageType type, ImageFile newImage, boolean remove) {
        String oldKey = member.getImageKey(type);
        if (newImage != null) {
            String newKey = type.newKey(member.getId(), newImage.extension());
            imageStorage.upload(newKey, newImage);
            member.changeImageKey(type, newKey);
            cleanUpAfterTransaction(oldKey, newKey);
        } else if (remove && oldKey != null) {
            member.changeImageKey(type, null);
            cleanUpAfterTransaction(oldKey, null);
        }
    }

    public String toUrl(Member member, MemberImageType type) {
        return imageStorage.toUrl(member.getImageKey(type));
    }

    // 회원 응답에 이미지 URL을 채운다 (가입·내 정보 조회·수정)
    public MemberResponse toMemberResponse(Member member, String planCode) {
        return MemberResponse.of(member, planCode,
                toUrl(member, MemberImageType.PROFILE), toUrl(member, MemberImageType.BACKGROUND));
    }

    // 로그인 응답 (프로필 사진만)
    public MemberSummaryResponse toSummaryResponse(Member member, String planCode) {
        return MemberSummaryResponse.of(member, planCode, toUrl(member, MemberImageType.PROFILE));
    }

    // 커밋되면 옛 파일을, 롤백되면 새 파일을 지운다
    private void cleanUpAfterTransaction(String oldKey, String newKey) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new IllegalStateException("회원 이미지 변경은 트랜잭션 안에서 호출해야 합니다.");
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_COMMITTED) {
                    deleteQuietly(oldKey);
                } else {
                    deleteQuietly(newKey);
                }
            }
        });
    }

    private void deleteQuietly(String key) {
        if (key == null) {
            return;
        }
        try {
            imageStorage.delete(key);
        } catch (RuntimeException e) {
            log.warn("이미지 파일 삭제 실패 (key={}): {}", key, e.toString());
        }
    }
}
