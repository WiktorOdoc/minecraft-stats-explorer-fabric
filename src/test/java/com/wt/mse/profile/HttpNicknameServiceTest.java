package com.wt.mse.profile;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

class HttpNicknameServiceTest {
    @Test
    void readsNameFromSessionServerResponse() {
        NicknameService.Result result = HttpNicknameService.parseName(
                "{\"id\":\"11111111111141118111111111111111\",\"name\":\"Alex\",\"properties\":[]}");
        assertEquals(new NicknameService.Found("Alex"), result);
    }

    @Test
    void emptyResponseMeansNotFound() {
        assertInstanceOf(NicknameService.NotFound.class, HttpNicknameService.parseName(""));
    }

    @Test
    void garbageResponseIsATemporaryFailure() {
        assertInstanceOf(NicknameService.Failed.class, HttpNicknameService.parseName("<html>"));
    }
}
