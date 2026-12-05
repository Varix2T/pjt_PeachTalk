package com.peachfive.peachtalk.character.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.peachfive.peachtalk.character.entity.Character;
import com.peachfive.peachtalk.character.repository.CharacterRepository;
import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.common.security.MemberAccessChecker;
import com.peachfive.peachtalk.common.storage.ImageStorage;
import com.peachfive.peachtalk.common.storage.StoredImage;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class CharacterBgmServiceTest {
    final CharacterRepository characters = mock(CharacterRepository.class);
    final ImageStorage storage = mock(ImageStorage.class);
    final MemberAccessChecker members = mock(MemberAccessChecker.class);
    final CharacterBgmService service = new CharacterBgmService(characters, storage, members);
    final String key = "characters/42/bgm/abc123.wav";

    void character(String path) {
        Character character = mock(Character.class);
        when(character.getBgmStorageKey()).thenReturn(path);
        when(characters.findById(42L)).thenReturn(Optional.of(character));
    }

    @Test void readsConfiguredExternalCharacterAndClosesStorageStream() throws Exception {
        character(key);
        byte[] wav = "RIFF1234WAVEdata".getBytes(StandardCharsets.US_ASCII);
        ByteArrayInputStream input = spy(new ByteArrayInputStream(wav));
        when(storage.read(key)).thenReturn(Optional.of(new StoredImage(input, "audio/wav", wav.length)));
        assertThat(service.read(7L, 42L).getByteArray()).isEqualTo(wav);
        verify(members).checkUsable(7L);
        verify(input).close();
    }

    @Test void suspendedMemberCannotFetchAnObject() {
        doThrow(new BusinessException(ErrorCode.MEMBER_SUSPENDED)).when(members).checkUsable(7L);
        assertThatThrownBy(() -> service.read(7L, 42L)).isInstanceOf(BusinessException.class);
        verifyNoInteractions(storage, characters);
    }

    @Test void rejectsMemberFilesAndOtherCharacterKeysBeforeStorageAccess() {
        for (String path : new String[]{"members/7/photo.png", "characters/43/bgm/a.wav", "characters/42/bgm/../a.wav"}) {
            character(path);
            assertThatThrownBy(() -> service.read(7L, 42L)).isInstanceOf(BusinessException.class);
        }
        verifyNoInteractions(storage);
    }

    @Test void absentBgmIsNotFoundWithoutFetchingStorage() {
        character(null);
        assertThatThrownBy(() -> service.read(7L, 42L)).isInstanceOf(BusinessException.class);
        verifyNoInteractions(storage);
    }

    @Test void oversizedContentClosesStreamWithoutAllocatingTheAdvertisedSize() throws Exception {
        character(key);
        ByteArrayInputStream input = spy(new ByteArrayInputStream(new byte[0]));
        when(storage.read(key)).thenReturn(Optional.of(new StoredImage(input, "audio/wav", CharacterBgmService.MAX_BYTES + 1L)));
        assertThatThrownBy(() -> service.read(7L, 42L)).isInstanceOf(BusinessException.class);
        verify(input).close();
    }

    @Test void nonWavObjectIsRejected() {
        character(key);
        when(storage.read(key)).thenReturn(Optional.of(new StoredImage(new ByteArrayInputStream("<html>invalid</html>".getBytes()), "audio/wav", 20)));
        assertThatThrownBy(() -> service.read(7L, 42L)).isInstanceOf(BusinessException.class);
    }
}
