package com.peachfive.peachtalk.character.controller;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.peachfive.peachtalk.character.service.CharacterBgmService;
import com.peachfive.peachtalk.common.security.LoginMember;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

class CharacterBgmControllerTest {
    MockMvc mvc() {
        CharacterBgmService service = mock(CharacterBgmService.class);
        when(service.read(7L, 42L)).thenReturn(new ByteArrayResource("RIFF1234WAVEdata".getBytes()));
        return MockMvcBuilders.standaloneSetup(new CharacterBgmController(service))
                .setCustomArgumentResolvers(new HandlerMethodArgumentResolver() {
                    public boolean supportsParameter(MethodParameter p) { return p.getParameterType() == LoginMember.class; }
                    public Object resolveArgument(MethodParameter p, ModelAndViewContainer m, NativeWebRequest r, WebDataBinderFactory f) {
                        return new LoginMember(7L, "USER");
                    }
                }).build();
    }

    @Test void deliversWavWithoutPublicCaching() throws Exception {
        mvc().perform(get("/characters/42/bgm"))
                .andExpect(status().isOk()).andExpect(content().contentType("audio/wav"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().bytes("RIFF1234WAVEdata".getBytes()));
    }

    @Test void supportsAudioPlayersByteRangeRequests() throws Exception {
        mvc().perform(get("/characters/42/bgm").header("Range", "bytes=0-3"))
                .andExpect(status().isPartialContent())
                .andExpect(header().string("Content-Range", "bytes 0-3/16"))
                .andExpect(content().bytes("RIFF".getBytes()));
    }

    @Test void rejectsUnsatisfiableRange() throws Exception {
        mvc().perform(get("/characters/42/bgm").header("Range", "bytes=99-100"))
                .andExpect(status().isRequestedRangeNotSatisfiable());
    }
}
