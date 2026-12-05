package com.peachfive.peachtalk.admin.service;

import com.peachfive.peachtalk.admin.dto.AdminPhotocardRatesRequest;
import com.peachfive.peachtalk.admin.dto.AdminPhotocardResponse;
import com.peachfive.peachtalk.admin.dto.AdminPhotocardsResponse;
import com.peachfive.peachtalk.admin.dto.AdminPhotocardsResponse.GradeRate;
import com.peachfive.peachtalk.admin.repository.AdminPhotocardRepository;
import com.peachfive.peachtalk.admin.repository.AdminPhotocardRepository.PhotocardRow;
import com.peachfive.peachtalk.character.repository.CharacterRepository;
import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.common.storage.ImageFile;
import com.peachfive.peachtalk.common.storage.ImageFileValidator;
import com.peachfive.peachtalk.common.storage.ImageStorage;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

// 관리자 포토카드 등록·등급 지정·등급 확률 설정 (S15P31C109-381)
// 여기서 넣은 카드와 확률을 뽑기(PhotocardDrawService, 379)가 쓰고, 회원은 사진첩(380)에서 본다
// 파일 정리는 캐릭터 사진(AdminCharacterImageService)과 같은 방식이다
//  - 올리기: 새 파일 업로드 → DB 저장. 롤백되면 방금 올린 파일을 지운다
//  - 삭제: DB에서 먼저 지우고, 커밋된 뒤 파일을 지운다. 파일 삭제가 실패해도 로그만 남긴다
// 관리자인지는 여기서 보지 않는다. /api/admin/** 경로에서 먼저 막는다 (329)
@Service
public class AdminPhotocardService {

    private static final Logger log = LoggerFactory.getLogger(AdminPhotocardService.class);
    private static final BigDecimal HUNDRED = new BigDecimal("100");

    private final AdminPhotocardRepository adminPhotocardRepository;
    private final CharacterRepository characterRepository;
    private final ImageStorage imageStorage;

    public AdminPhotocardService(AdminPhotocardRepository adminPhotocardRepository,
                                 CharacterRepository characterRepository, ImageStorage imageStorage) {
        this.adminPhotocardRepository = adminPhotocardRepository;
        this.characterRepository = characterRepository;
        this.imageStorage = imageStorage;
    }

    @Transactional(readOnly = true)
    public AdminPhotocardsResponse getPhotocards(Long characterId) {
        checkCharacterExists(characterId);
        List<PhotocardRow> cards = adminPhotocardRepository.findCards(characterId);
        List<GradeRate> gradeRates = adminPhotocardRepository.findGradeRates(characterId).stream()
                .map(rate -> new GradeRate(rate.gradeCode(), rate.gradeName(), rate.ratePercent(),
                        cards.stream().filter(card -> card.gradeCode().equals(rate.gradeCode())).count()))
                .toList();
        return new AdminPhotocardsResponse(cards.stream().map(this::toResponse).toList(), gradeRates);
    }

    // 포토카드 한 장 등록. 등록하면 바로 뽑기 대상이 된다 (그 캐릭터의 확률이 정해져 있을 때)
    @Transactional
    public AdminPhotocardResponse register(Long characterId, String gradeCode, MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "사진 파일을 선택해 주세요.");
        }
        checkGrade(gradeCode);
        ImageFile imageFile = ImageFileValidator.validate(file); // 5MB 초과 413, jpg·png 아님 422
        checkCharacterExists(characterId);

        // 예) photocards/3/7f3a9c2e....png. photocards/로 시작해야 이미지 조회 권한 규칙(PhotocardImageAccessPolicy)이 맡는다
        String imageKey = "photocards/" + characterId + "/" + UUID.randomUUID().toString().replace("-", "")
                + "." + imageFile.extension();
        imageStorage.upload(imageKey, imageFile);
        afterTransaction(null, imageKey); // 롤백되면 방금 올린 파일 삭제
        Long photocardId = adminPhotocardRepository.insertCard(characterId, gradeCode, imageKey);
        return toResponse(findCard(photocardId));
    }

    // 등급만 바꾼다. 이미 얻은 회원의 사진첩에도 바뀐 등급으로 보인다
    @Transactional
    public AdminPhotocardResponse changeGrade(Long photocardId, String gradeCode) {
        checkGrade(gradeCode);
        findCard(photocardId);
        adminPhotocardRepository.updateGrade(photocardId, gradeCode);
        return toResponse(findCard(photocardId));
    }

    // 잘못 올린 카드 지우기. 한 명이라도 얻은 카드는 지울 수 없다 (회원 사진첩에서 사라지지 않게)
    @Transactional
    public void delete(Long photocardId) {
        PhotocardRow card = findCard(photocardId);
        if (card.ownerCount() > 0) {
            throw new BusinessException(ErrorCode.PHOTOCARD_ALREADY_OWNED);
        }
        adminPhotocardRepository.deleteCard(photocardId);
        afterTransaction(card.imageKey(), null); // 커밋되면 파일 삭제
    }

    // 캐릭터의 등급 확률을 통째로 저장한다
    // 모든 등급을 한 번씩, 각각 0~100(소수 둘째 자리까지), 합이 정확히 100이어야 한다
    @Transactional
    public AdminPhotocardsResponse saveGradeRates(Long characterId, AdminPhotocardRatesRequest request) {
        checkCharacterExists(characterId);
        if (request == null || request.rates() == null) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "rates는 필수입니다.");
        }
        List<String> gradeCodes = adminPhotocardRepository.findGradeCodes();
        Map<String, BigDecimal> rateByGrade = new LinkedHashMap<>();
        for (AdminPhotocardRatesRequest.Rate rate : request.rates()) {
            if (rate == null || rate.gradeCode() == null || !gradeCodes.contains(rate.gradeCode())) {
                throw new BusinessException(ErrorCode.VALIDATION_FAILED, "없는 등급이 있습니다.");
            }
            if (rateByGrade.containsKey(rate.gradeCode())) {
                throw new BusinessException(ErrorCode.VALIDATION_FAILED, "같은 등급이 중복되어 있습니다.");
            }
            BigDecimal value = rate.ratePercent();
            if (value == null || value.signum() < 0 || value.compareTo(HUNDRED) > 0
                    || value.stripTrailingZeros().scale() > 2) {
                throw new BusinessException(ErrorCode.VALIDATION_FAILED,
                        "확률은 0 이상 100 이하, 소수 둘째 자리까지 입력해 주세요.");
            }
            rateByGrade.put(rate.gradeCode(), value);
        }
        if (rateByGrade.size() != gradeCodes.size()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "모든 등급의 확률을 입력해 주세요.");
        }
        BigDecimal sum = rateByGrade.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        if (sum.compareTo(HUNDRED) != 0) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED,
                    "확률의 합이 100이어야 합니다. (지금 " + sum.stripTrailingZeros().toPlainString() + ")");
        }
        adminPhotocardRepository.replaceGradeRates(characterId, rateByGrade);
        return getPhotocards(characterId);
    }

    private PhotocardRow findCard(Long photocardId) {
        return adminPhotocardRepository.findCard(photocardId)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    }

    private void checkGrade(String gradeCode) {
        if (gradeCode == null || !adminPhotocardRepository.findGradeCodes().contains(gradeCode)) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "등급을 선택해 주세요.");
        }
    }

    private void checkCharacterExists(Long characterId) {
        if (!characterRepository.existsById(characterId)) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
    }

    private AdminPhotocardResponse toResponse(PhotocardRow card) {
        return new AdminPhotocardResponse(card.id(), card.characterId(), card.gradeCode(), card.gradeName(),
                imageStorage.toUrl(card.imageKey()), card.ownerCount(), card.createdAt());
    }

    // 커밋되면 deleteOnCommit 파일을, 롤백되면 deleteOnRollback 파일(방금 올린 것)을 지운다
    private void afterTransaction(String deleteOnCommit, String deleteOnRollback) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                deleteQuietly(status == STATUS_COMMITTED ? deleteOnCommit : deleteOnRollback);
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
            log.warn("포토카드 파일 삭제 실패 (key={}): {}", key, e.toString());
        }
    }
}
