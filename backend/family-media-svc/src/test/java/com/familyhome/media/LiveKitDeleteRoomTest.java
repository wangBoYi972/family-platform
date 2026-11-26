package com.familyhome.media;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.familyhome.media.dto.CallStartDTO;
import com.familyhome.media.service.CallService;
import com.familyhome.media.service.LiveKitRoomAdmin;
import com.familyhome.media.vo.CallVO;
import com.familyhome.security.SessionPrincipal;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.server.ResponseStatusException;

/** 通话结束在服务端删 LiveKit 房间：触发/越权/幂等/失败隔离/disabled 不发起。 */
@SpringBootTest(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:delete-room-test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "spring.cloud.nacos.discovery.enabled=false",
            "family.messaging.enabled=false",
            "family.media.verify-members=false",
            "family.media.turn.secret=test-turn-secret",
            "family.auth.jwt-secret=delete-room-test-secret-32-bytes",
            "family.clients.user-url=http://127.0.0.1:18081",
            "family.clients.file-url=http://127.0.0.1:18087",
            "family.livekit.enabled=true",
            "family.livekit.api-key=test-key",
            "family.livekit.api-secret=delete-room-test-api-secret-32bytes",
            "family.livekit.public-url=wss://test.example.com",
            "family.livekit.internal-url=http://127.0.0.1:1"
        })
class LiveKitDeleteRoomTest {
    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry r) {
        r.add("FAMILY_JWT_SECRET", () -> UUID.randomUUID() + "" + UUID.randomUUID());
    }

    @Autowired CallService calls;
    @MockBean LiveKitRoomAdmin roomAdmin;

    private final SessionPrincipal caller = new SessionPrincipal(11, 101, "MEMBER", "s1", "family");
    private final SessionPrincipal callee = new SessionPrincipal(12, 101, "MEMBER", "s2", "family");
    private final SessionPrincipal foreign = new SessionPrincipal(91, 902, "MEMBER", "s9", "family");

    private CallVO start() {
        return calls.start(caller, null, new CallStartDTO("DIRECT", "VIDEO", callee.userId(), null));
    }

    @Test
    @DisplayName("发起者 end() 触发删房一次")
    void endTriggersDelete() {
        CallVO call = start();
        calls.end(caller, call.id());
        verify(roomAdmin, times(1)).deleteRoom(call.id());
    }

    @Test
    @DisplayName("非发起人 end() 403，且不删房")
    void nonCallerForbidden() {
        CallVO call = start();
        assertThatThrownBy(() -> calls.end(callee, call.id()))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("403");
        verify(roomAdmin, never()).deleteRoom(anyString());
        calls.end(caller, call.id()); // 清理，避免影响后续用例
        clearInvocations(roomAdmin); // 清理动作本身会删房，不影响本用例断言
    }

    @Test
    @DisplayName("跨家庭 end() 404，且不删房")
    void crossHouseholdNotFound() {
        CallVO call = start();
        assertThatThrownBy(() -> calls.end(foreign, call.id()))
                .isInstanceOf(ResponseStatusException.class);
        verify(roomAdmin, never()).deleteRoom(anyString());
        calls.end(caller, call.id()); // 清理
        clearInvocations(roomAdmin);
    }

    @Test
    @DisplayName("重复 end() 幂等：只删房一次")
    void endIsIdempotent() {
        CallVO call = start();
        calls.end(caller, call.id());
        calls.end(caller, call.id());
        verify(roomAdmin, times(1)).deleteRoom(call.id());
    }

    @Test
    @DisplayName("删房失败不影响挂断响应（roomAdmin 内部吞错）")
    void deleteFailureDoesNotBreakHangup() {
        CallVO call = start();
        doThrow(new RuntimeException("SFU down")).when(roomAdmin).deleteRoom(anyString());
        assertThatCode(() -> calls.end(caller, call.id())).doesNotThrowAnyException();
        verify(roomAdmin, times(1)).deleteRoom(call.id());
    }
}
