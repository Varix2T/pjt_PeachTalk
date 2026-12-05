package com.peachfive.peachtalk.admin.service;

import com.peachfive.peachtalk.admin.dto.AdminCharacterImageResponse;
import com.peachfive.peachtalk.admin.dto.AdminCharacterImagesResponse;
import com.peachfive.peachtalk.character.entity.CharacterImage;
import com.peachfive.peachtalk.character.entity.CharacterImageType;
import com.peachfive.peachtalk.character.repository.CharacterImageRepository;
import com.peachfive.peachtalk.character.repository.CharacterRepository;
import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.common.storage.ImageFile;
import com.peachfive.peachtalk.common.storage.ImageFileValidator;
import com.peachfive.peachtalk.common.storage.ImageStorage;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

// 관리자 캐릭터 갤러리·배경 사진 올리기·정리 (S15P31C109-360)
// 결과는 앱 캐릭터 목록·상세 조회(359)에 바로 반영된다. 갤러리 1순위 사진이 앱 대표 사진(profileImageUrl)
// DB(키)와 저장소(파일)가 따로라서 회원 이미지(MemberImageService)와 같은 방식으로 파일을 정리한다
//  - 올리기: 새 파일 업로드 → DB 저장. 커밋되면 교체 전 배경 파일을 지우고, 롤백되면 방금 올린 파일을 지운다
//  - 정리: DB에서 먼저 지우고, 커밋된 뒤 파일을 지운다. 파일 삭제가 실패해도 로그만 남긴다
//    (DB에 없는 키는 CharacterImageAccessPolicy가 막으므로 앱에는 보이지 않는다)
// 관리자인지는 여기서 보지 않는다. /api/admin/** 경로에서 먼저 막는다 (329)
@Service
public class AdminCharacterImageService {

    private static final Logger log = LoggerFactory.getLogger(AdminCharacterImageService.class);

    private final CharacterRepository characterRepository;
    private final CharacterImageRepository characterImageRepository;
    private final ImageStorage imageStorage;
    private final int galleryMaxCount;

    public AdminCharacterImageService(CharacterRepository characterRepository,
                                      CharacterImageRepository characterImageRepository,
                                      ImageStorage imageStorage,
                                      @Value("${peachtalk.character-image.gallery-max-count}") int galleryMaxCount) {
        this.characterRepository = characterRepository;
        this.characterImageRepository = characterImageRepository;
        this.imageStorage = imageStorage;
        this.galleryMaxCount = galleryMaxCount;
    }

    // 캐릭터 사진 전체 (관리자 캐릭터 상세 응답에 넣는다). 캐릭터가 있는지는 부르는 쪽이 확인한다
    @Transactional(readOnly = true)
    public AdminCharacterImagesResponse getImages(Long characterId) {
        List<CharacterImage> images = characterImageRepository.findByCharacterIdOrderBySortOrderAscIdAsc(characterId);
        List<AdminCharacterImageResponse> gallery = images.stream()
                .filter(CharacterImage::isGallery)
                .map(this::toResponse)
                .toList();
        AdminCharacterImageResponse background = images.stream()
                .filter(CharacterImage::isBackground)
                .findFirst()
                .map(this::toResponse)
                .orElse(null);
        return new AdminCharacterImagesResponse(gallery, background);
    }

    // 사진 한 장 올리기. type: GALLERY(맨 뒤에 추가) 또는 BACKGROUND(지정·교체)
    // 갤러리 장수는 잠금 없이 센다. 관리자 둘이 동시에 올리면 최대 장수를 살짝 넘을 수 있다 (관리자 전용이라 감수)
    @Transactional
    public AdminCharacterImageResponse upload(Long characterId, String type, MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "사진 파일을 선택해 주세요.");
        }
        CharacterImageType imageType = parseType(type);
        ImageFile imageFile = ImageFileValidator.validate(file); // 5MB 초과 413, jpg·png 아님 422
        checkCharacterExists(characterId);

        CharacterImage image = imageType == CharacterImageType.GALLERY
                ? addGallery(characterId, imageFile)
                : replaceBackground(characterId, imageFile);
        return toResponse(image);
    }

    // 사진 정리: 보낸 갤러리 ID 순서대로 sort_order를 0부터 다시 매기고, 목록에 없는 사진은 지운다
    // backgroundImageId: 지금 배경의 ID면 그대로 두고, null이면 배경을 지운다
    // 화면을 연 뒤 다른 관리자가 올린 사진은 목록에 없으므로 함께 지워진다 (동시에 고치지 않는다는 전제)
    @Transactional
    public AdminCharacterImagesResponse arrange(Long characterId, List<Long> galleryImageIds, Long backgroundImageId) {
        if (galleryImageIds == null) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "galleryImageIds는 필수입니다.");
        }
        if (new HashSet<>(galleryImageIds).size() != galleryImageIds.size()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "같은 사진 ID가 중복되어 있습니다.");
        }
        checkCharacterExists(characterId);

        List<CharacterImage> images = characterImageRepository.findByCharacterIdOrderBySortOrderAscIdAsc(characterId);
        Map<Long, CharacterImage> gallery = images.stream()
                .filter(CharacterImage::isGallery)
                .collect(Collectors.toMap(CharacterImage::getId, Function.identity()));
        Optional<CharacterImage> background = images.stream().filter(CharacterImage::isBackground).findFirst();

        // null 원소, 배경 ID, 다른 캐릭터의 사진 ID는 모두 여기서 걸린다
        if (!galleryImageIds.stream().allMatch(id -> id != null && gallery.containsKey(id))) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "이 캐릭터의 갤러리 사진이 아닌 ID가 있습니다.");
        }
        if (backgroundImageId != null
                && background.map(image -> !image.getId().equals(backgroundImageId)).orElse(true)) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "이 캐릭터의 배경 사진이 아닙니다.");
        }

        // 목록에 없는 갤러리 사진과, null로 보낸 배경을 지운다
        List<CharacterImage> removed = new ArrayList<>(gallery.values().stream()
                .filter(image -> !galleryImageIds.contains(image.getId()))
                .toList());
        if (backgroundImageId == null) {
            background.ifPresent(removed::add);
        }
        characterImageRepository.deleteAll(removed);
        deleteFilesAfterCommit(removed.stream().map(CharacterImage::getImageKey).toList(), null);

        List<AdminCharacterImageResponse> galleryResponses = new ArrayList<>();
        for (int order = 0; order < galleryImageIds.size(); order++) {
            CharacterImage image = gallery.get(galleryImageIds.get(order));
            image.changeSortOrder(order);
            galleryResponses.add(toResponse(image));
        }
        AdminCharacterImageResponse backgroundResponse = backgroundImageId == null
                ? null
                : background.map(this::toResponse).orElse(null);
        return new AdminCharacterImagesResponse(galleryResponses, backgroundResponse);
    }

    private CharacterImage addGallery(Long characterId, ImageFile imageFile) {
        long count = characterImageRepository.countByCharacterIdAndImageType(characterId, CharacterImageType.GALLERY);
        if (count >= galleryMaxCount) {
            throw new BusinessException(ErrorCode.CHARACTER_IMAGE_LIMIT_EXCEEDED,
                    "갤러리 사진은 최대 " + galleryMaxCount + "장까지 등록할 수 있습니다.");
        }
        // 맨 뒤 = 지금 가장 큰 순서 + 1. 처음이면 0
        int sortOrder = characterImageRepository
                .findFirstByCharacterIdAndImageTypeOrderBySortOrderDescIdDesc(characterId, CharacterImageType.GALLERY)
                .map(last -> last.getSortOrder() + 1)
                .orElse(0);

        String newKey = uploadFile(characterId, CharacterImageType.GALLERY, imageFile);
        deleteFilesAfterCommit(List.of(), newKey);
        return characterImageRepository.save(
                CharacterImage.create(characterId, CharacterImageType.GALLERY, newKey, sortOrder));
    }

    // 배경이 있으면 행(ID)은 그대로 두고 키만 바꾼다. 없으면 새로 만든다 (순서는 항상 0)
    private CharacterImage replaceBackground(Long characterId, ImageFile imageFile) {
        Optional<CharacterImage> current =
                characterImageRepository.findByCharacterIdAndImageType(characterId, CharacterImageType.BACKGROUND);
        String newKey = uploadFile(characterId, CharacterImageType.BACKGROUND, imageFile);
        if (current.isPresent()) {
            CharacterImage background = current.get();
            deleteFilesAfterCommit(List.of(background.getImageKey()), newKey); // 커밋되면 교체 전 파일 삭제
            background.changeImageKey(newKey);
            return background;
        }
        deleteFilesAfterCommit(List.of(), newKey);
        return characterImageRepository.save(
                CharacterImage.create(characterId, CharacterImageType.BACKGROUND, newKey, 0));
    }

    // 새 키로 올린다. 업로드 실패는 저장소가 503으로 바꾼다
    // 부르는 쪽은 DB를 바꾸기 전에 deleteFilesAfterCommit으로 "롤백되면 이 파일 삭제"를 걸어 둔다
    private String uploadFile(Long characterId, CharacterImageType type, ImageFile imageFile) {
        String newKey = type.newKey(characterId, imageFile.extension());
        imageStorage.upload(newKey, imageFile);
        return newKey;
    }

    private CharacterImageType parseType(String type) {
        if (type != null) {
            for (CharacterImageType value : CharacterImageType.values()) {
                if (value.name().equals(type)) {
                    return value;
                }
            }
        }
        throw new BusinessException(ErrorCode.VALIDATION_FAILED, "사진 종류는 GALLERY 또는 BACKGROUND여야 합니다.");
    }

    private void checkCharacterExists(Long characterId) {
        if (!characterRepository.existsById(characterId)) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
    }

    private AdminCharacterImageResponse toResponse(CharacterImage image) {
        return AdminCharacterImageResponse.of(image, imageStorage.toUrl(image.getImageKey()));
    }

    // 커밋되면 deleteOnCommit 파일들을, 롤백되면 deleteOnRollback 파일(방금 올린 것)을 지운다
    private void deleteFilesAfterCommit(List<String> deleteOnCommit, String deleteOnRollback) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new IllegalStateException("캐릭터 사진 변경은 트랜잭션 안에서 호출해야 합니다.");
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_COMMITTED) {
                    deleteOnCommit.forEach(AdminCharacterImageService.this::deleteQuietly);
                } else {
                    deleteQuietly(deleteOnRollback);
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
            log.warn("캐릭터 사진 파일 삭제 실패 (key={}): {}", key, e.toString());
        }
    }
}
